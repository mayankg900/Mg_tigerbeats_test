package com.tigerbeats.armaco

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class BoostBarEdge(val id: String, val label: String) {
    LEFT("left", "Left Edge"),
    RIGHT("right", "Right Edge");

    companion object {
        fun fromId(id: String?): BoostBarEdge =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: RIGHT
    }
}

enum class BoostBarHandleMetric(val id: String, val label: String) {
    HZ("hz", "Hz"),
    RAM("ram", "RAM %"),
    TEMP("temp", "Temp °C");

    companion object {
        fun fromId(id: String?): BoostBarHandleMetric =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: HZ
    }
}

data class FloatingBoostBarState(
    val isRunning: Boolean = false,
    val isExpanded: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val edge: BoostBarEdge = BoostBarEdge.RIGHT,
    val metric: BoostBarHandleMetric = BoostBarHandleMetric.HZ,
    val compactHandle: Boolean = false,
    val handleYOffsetPx: Int = 420
)

/**
 * Controller object bridging MGarmacSystemLabScreen Compose UI and the real
 * SYSTEM_ALERT_WINDOW Floating Edge Boost Toggle Bar foreground service.
 */
object FloatingBoostBarController {
    const val PREFS_NAME = "mgarmac_boost_bar_prefs"
    private const val KEY_EDGE = "edge"
    private const val KEY_METRIC = "metric"
    private const val KEY_COMPACT = "compact"
    private const val KEY_Y_OFFSET = "handle_y_px"

    private val _state = MutableStateFlow(FloatingBoostBarState())
    val state: StateFlow<FloatingBoostBarState> = _state.asStateFlow()

    fun syncFromSystem(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val granted = Settings.canDrawOverlays(app)
        _state.update {
            it.copy(
                hasOverlayPermission = granted,
                edge = BoostBarEdge.fromId(prefs.getString(KEY_EDGE, null)),
                metric = BoostBarHandleMetric.fromId(prefs.getString(KEY_METRIC, null)),
                compactHandle = prefs.getBoolean(KEY_COMPACT, false),
                handleYOffsetPx = prefs.getInt(KEY_Y_OFFSET, 420).coerceAtLeast(80)
            )
        }
    }

    fun requestOverlayPermission(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            MGarmacSystemOptimizer.openAppDetailsSettings(context)
        }
    }

    fun start(context: Context): Boolean {
        val app = context.applicationContext
        syncFromSystem(app)
        if (!Settings.canDrawOverlays(app)) {
            Toast.makeText(app, "Grant 'Display over other apps' to enable Edge Toggle Bar", Toast.LENGTH_LONG).show()
            requestOverlayPermission(app)
            return false
        }
        val intent = Intent(app, FloatingBoostBarService::class.java).apply {
            action = FloatingBoostBarService.ACTION_START
        }
        runCatching { ContextCompat.startForegroundService(app, intent) }
            .onFailure {
                Toast.makeText(app, "Could not start Edge Toggle Bar", Toast.LENGTH_SHORT).show()
                return false
            }
        return true
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        runCatching {
            app.stopService(Intent(app, FloatingBoostBarService::class.java))
        }
        _state.update { it.copy(isRunning = false, isExpanded = false) }
    }

    fun setEdge(context: Context, edge: BoostBarEdge) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_EDGE, edge.id)
            .apply()
        _state.update { it.copy(edge = edge) }
        sendRefreshIfRunning(app)
    }

    fun setMetric(context: Context, metric: BoostBarHandleMetric) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_METRIC, metric.id)
            .apply()
        _state.update { it.copy(metric = metric) }
        sendRefreshIfRunning(app)
    }

    fun setCompact(context: Context, compact: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_COMPACT, compact)
            .apply()
        _state.update { it.copy(compactHandle = compact) }
        sendRefreshIfRunning(app)
    }

    internal fun saveHandleYOffset(context: Context, yPx: Int) {
        val safe = yPx.coerceAtLeast(60)
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_Y_OFFSET, safe)
            .apply()
        _state.update { it.copy(handleYOffsetPx = safe) }
    }

    internal fun markRunning(running: Boolean, expanded: Boolean = false) {
        _state.update { it.copy(isRunning = running, isExpanded = expanded) }
    }

    private fun sendRefreshIfRunning(app: Context) {
        if (!_state.value.isRunning) return
        val intent = Intent(app, FloatingBoostBarService::class.java).apply {
            action = FloatingBoostBarService.ACTION_REFRESH_LAYOUT
        }
        runCatching { app.startService(intent) }
    }
}

/**
 * Lightweight, real Android overlay Service implementing the MohaLab-style
 * floating Liquid Glass Edge Boost Toggle Bar & slide-out quick controls panel.
 */
class FloatingBoostBarService : Service() {

    private var windowManager: WindowManager? = null
    private var handleView: View? = null
    private var panelView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelParams: WindowManager.LayoutParams? = null

    private var handleDotView: View? = null
    private var handleLabelView: TextView? = null
    private var panelRamText: TextView? = null
    private var panelTempText: TextView? = null
    private var panelHzText: TextView? = null
    private var panelFreeText: TextView? = null
    private var panelModeButtons = mutableListOf<Pair<MGarmacPerformanceMode, TextView>>()
    private var audioToggleLabel: TextView? = null
    private var muteToggleLabel: TextView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var isExpanded = false

    private val telemetryRunnable = object : Runnable {
        override fun run() {
            val snap = MGarmacSystemOptimizer.refreshTelemetry(applicationContext)
            updateHandleDisplay(snap)
            if (isExpanded) {
                updatePanelDisplay(snap)
                handler.postDelayed(this, 2_000L)
            } else {
                handler.postDelayed(this, 8_000L)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        FloatingBoostBarController.syncFromSystem(this)
        ensureNotificationChannel()
        startAsForeground()

        if (!Settings.canDrawOverlays(this)) {
            FloatingBoostBarController.markRunning(false, false)
            stopSelf()
            return
        }

        attachHandle()
        FloatingBoostBarController.markRunning(running = true, expanded = false)
        handler.post(telemetryRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                FloatingBoostBarController.markRunning(false, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_LAYOUT -> {
                rebuildHandleLayout()
                if (isExpanded) {
                    collapsePanel()
                    expandPanel()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        removeHandle()
        removePanel()
        FloatingBoostBarController.markRunning(running = false, expanded = false)
        super.onDestroy()
    }

    private fun startAsForeground() {
        val openIntent = Intent(this, SystemArmacoActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPi = PendingIntent.getActivity(
            this, 10, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, FloatingBoostBarService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this, 11, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tigerbeats)
            .setContentTitle("MGarmac-o Edge Toggle Bar")
            .setContentText("Tap handle on screen edge for quick controls")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, "Turn Off", stopPi)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "MGarmac-o Edge Toggle Bar",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the floating quick-control edge bar responsive"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHandle() {
        val wm = windowManager ?: return
        removeHandle()
        val st = FloatingBoostBarController.state.value
        val isRight = st.edge == BoostBarEdge.RIGHT
        val isCompact = st.compactHandle

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val padH = dp(if (isCompact) 7 else 9)
            val padV = dp(if (isCompact) 10 else 13)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#E00A192F"), Color.parseColor("#CC060D1A"))
            ).apply {
                cornerRadii = if (isRight) {
                    floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f, dp(16).toFloat(), dp(16).toFloat())
                } else {
                    floatArrayOf(0f, 0f, dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f)
                }
                setStroke(dp(1), Color.parseColor("#9938BDF8"))
            }
            elevation = dp(8).toFloat()
        }

        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#22E58B"))
            }
        }
        root.addView(dot, LinearLayout.LayoutParams(dp(7), dp(7)).apply {
            bottomMargin = dp(5)
        })
        handleDotView = dot

        val label = TextView(this).apply {
            setTextColor(Color.parseColor("#F4F8FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isCompact) 9f else 10f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            text = "60"
        }
        root.addView(label)
        handleLabelView = label

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or if (isRight) Gravity.END else Gravity.START
            x = 0
            y = st.handleYOffsetPx
        }

        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var moved = false

        root.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downRawY
                    val dx = ev.rawX - downRawX
                    if (abs(dy) > dp(6) || abs(dx) > dp(12)) moved = true
                    if (moved) {
                        val maxY = (resources.displayMetrics.heightPixels - dp(120)).coerceAtLeast(100)
                        params.y = (startY + dy.roundToInt()).coerceIn(dp(48), maxY)
                        runCatching { wm.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        if (isExpanded) collapsePanel() else expandPanel()
                    } else {
                        FloatingBoostBarController.saveHandleYOffset(this, params.y)
                        val midScreen = resources.displayMetrics.widthPixels / 2f
                        val nextEdge = if (ev.rawX < midScreen) BoostBarEdge.LEFT else BoostBarEdge.RIGHT
                        if (nextEdge != FloatingBoostBarController.state.value.edge) {
                            FloatingBoostBarController.setEdge(this, nextEdge)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        handleView = root
        handleParams = params
        runCatching { wm.addView(root, params) }
        updateHandleDisplay(MGarmacSystemOptimizer.telemetry.value)
    }

    private fun rebuildHandleLayout() {
        attachHandle()
    }

    private fun removeHandle() {
        handleView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        handleView = null
    }

    private fun expandPanel() {
        val wm = windowManager ?: return
        if (panelView != null) return
        isExpanded = true
        FloatingBoostBarController.markRunning(running = true, expanded = true)

        val st = FloatingBoostBarController.state.value
        val isRight = st.edge == BoostBarEdge.RIGHT
        val panelWidth = dp(264).coerceAtMost((resources.displayMetrics.widthPixels * 0.78f).toInt())

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#EC0B1B31"), Color.parseColor("#E8060E1C"))
            ).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.parseColor("#A638BDF8"))
            }
            elevation = dp(14).toFloat()
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "MGarmac-o Boost"
            setTextColor(Color.parseColor("#F4F8FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(title)

        header.addView(makeHeaderPill("OFF", "#FB7185") {
            FloatingBoostBarController.stop(this)
        })
        header.addView(View(this), LinearLayout.LayoutParams(dp(6), 1))
        header.addView(makeHeaderPill("×", "#9FB4CC") {
            collapsePanel()
        })
        card.addView(header)

        // Live Telemetry Strip
        val vitalsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#24000000"))
                setStroke(dp(1), Color.parseColor("#26FFFFFF"))
            }
        }
        val ramV = makeVitalCell("RAM", "--%", "#38BDF8"); panelRamText = ramV.second
        val tempV = makeVitalCell("TEMP", "--°", "#2DD4BF"); panelTempText = tempV.second
        val hzV = makeVitalCell("DISP", "--Hz", "#38BDF8"); panelHzText = hzV.second
        val freeV = makeVitalCell("FREE", "--G", "#22E58B"); panelFreeText = freeV.second
        listOf(ramV.first, tempV.first, hzV.first, freeV.first).forEach {
            vitalsRow.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        card.addView(vitalsRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        // 3-Mode Performance Pill Bar
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#40000000"))
                setStroke(dp(1), Color.parseColor("#1FFFFFFF"))
            }
        }
        panelModeButtons.clear()
        listOf(
            MGarmacPerformanceMode.POWER_SAVE to "Power",
            MGarmacPerformanceMode.BALANCED to "Balanced",
            MGarmacPerformanceMode.PERFORMANCE to "Perf"
        ).forEach { (mode, lbl) ->
            val tv = TextView(this).apply {
                text = lbl
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(4), dp(9), dp(4), dp(9))
                setOnClickListener {
                    MGarmacSystemOptimizer.applyPerformanceMode(applicationContext, mode)
                    updatePanelDisplay(MGarmacSystemOptimizer.refreshTelemetry(applicationContext))
                }
            }
            panelModeButtons.add(mode to tv)
            modeRow.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        card.addView(modeRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        // 2x4 Quick Toggle Action Grid
        val gridRows = listOf(
            listOf(
                makeActionButton("Audio", "#38BDF8") {
                    val live = SystemArmacoEngine.state.value.isEnabled && SystemArmacoEngine.state.value.isServiceRunning
                    if (live) SystemArmacoEngine.stop(applicationContext) else SystemArmacoEngine.start(applicationContext)
                    updatePanelDisplay(MGarmacSystemOptimizer.telemetry.value)
                }.also { audioToggleLabel = it },
                makeActionButton("Mute", "#FFB020") {
                    val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    if (am != null) {
                        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                        if (cur == 0) {
                            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.6f).roundToInt().coerceAtLeast(1), 0)
                        } else {
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                        }
                        updatePanelDisplay(MGarmacSystemOptimizer.telemetry.value)
                    }
                }.also { muteToggleLabel = it }
            ),
            listOf(
                makeActionButton("Clean Cache", "#22E58B") {
                    val res = MGarmacSystemOptimizer.cleanAppCache(applicationContext)
                    val msg = if (res.bytesFreed > 0L) {
                        "Freed ${MGarmacSystemOptimizer.formatBytes(res.bytesFreed)}"
                    } else "Cache already clean"
                    Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                    updatePanelDisplay(MGarmacSystemOptimizer.telemetry.value)
                },
                makeActionButton("Trim RAM", "#38BDF8") {
                    val res = MGarmacSystemOptimizer.trimMemoryAndMeasure(applicationContext)
                    Toast.makeText(
                        applicationContext,
                        if (res.deltaMb > 0L) "Trimmed +${res.deltaMb} MB free" else "Memory trimmed (${res.availableAfterMb} MB free)",
                        Toast.LENGTH_SHORT
                    ).show()
                    updatePanelDisplay(MGarmacSystemOptimizer.telemetry.value)
                }
            ),
            listOf(
                makeActionButton("Focus / DND", "#FFB020") {
                    collapsePanel()
                    MGarmacSystemOptimizer.openDndSettings(applicationContext)
                },
                makeActionButton("Refresh Hz", "#2DD4BF") {
                    collapsePanel()
                    MGarmacSystemOptimizer.openDisplaySettings(applicationContext)
                }
            ),
            listOf(
                makeActionButton("AdGuard DNS", "#22E58B") {
                    collapsePanel()
                    MGarmacSystemOptimizer.copyDnsHostAndOpenSettings(applicationContext, "dns.adguard-dns.com")
                },
                makeActionButton("Open Lab", "#F4F8FF") {
                    collapsePanel()
                    startActivity(
                        Intent(this, SystemArmacoActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    )
                }
            )
        )

        gridRows.forEach { rowItems ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowItems.forEachIndexed { idx, btn ->
                r.addView(btn, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    if (idx == 0) marginEnd = dp(4) else marginStart = dp(4)
                })
            }
            card.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
        }

        val maxPanelTop = (resources.displayMetrics.heightPixels - dp(390)).coerceAtLeast(dp(56))
        val targetY = st.handleYOffsetPx.coerceIn(dp(56), maxPanelTop)

        val params = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or if (isRight) Gravity.END else Gravity.START
            x = dp(52)
            y = targetY
        }

        panelView = card
        panelParams = params
        runCatching { wm.addView(card, params) }

        val snap = MGarmacSystemOptimizer.refreshTelemetry(applicationContext)
        updateHandleDisplay(snap)
        updatePanelDisplay(snap)
        handler.removeCallbacks(telemetryRunnable)
        handler.postDelayed(telemetryRunnable, 2_000L)
    }

    private fun collapsePanel() {
        panelView?.let { v ->
            runCatching { windowManager?.removeView(v) }
        }
        panelView = null
        panelParams = null
        isExpanded = false
        FloatingBoostBarController.markRunning(running = true, expanded = false)
    }

    private fun removePanel() {
        collapsePanel()
    }

    private fun updateHandleDisplay(snap: DeviceTelemetrySnapshot) {
        val st = FloatingBoostBarController.state.value
        val text = when (st.metric) {
            BoostBarHandleMetric.HZ -> "${snap.refreshRateHz.roundToInt()}\nHz"
            BoostBarHandleMetric.RAM -> "${snap.ramUsedPercent}%\nRAM"
            BoostBarHandleMetric.TEMP -> if (snap.batteryTempCelsius > 0f) {
                "${snap.batteryTempCelsius.roundToInt()}°\nC"
            } else "${snap.batteryPercent}%\nBAT"
        }
        handleLabelView?.text = text

        val dotColor = when {
            snap.ramUsedPercent >= 85 || snap.batteryTempCelsius >= 42f -> Color.parseColor("#FB7185")
            snap.ramUsedPercent >= 70 || snap.batteryTempCelsius >= 38f -> Color.parseColor("#FFB020")
            else -> Color.parseColor("#22E58B")
        }
        (handleDotView?.background as? GradientDrawable)?.setColor(dotColor)
    }

    private fun updatePanelDisplay(snap: DeviceTelemetrySnapshot) {
        panelRamText?.text = "${snap.ramUsedPercent}%"
        panelTempText?.text = if (snap.batteryTempCelsius > 0f) {
            String.format(Locale.US, "%.1f°", snap.batteryTempCelsius)
        } else "${snap.batteryPercent}%"
        panelHzText?.text = "${snap.refreshRateHz.roundToInt()}Hz"
        panelFreeText?.text = String.format(Locale.US, "%.0fG", snap.storageFreeGb)

        val curMode = MGarmacSystemOptimizer.performanceMode.value
        panelModeButtons.forEach { (mode, tv) ->
            val active = mode == curMode
            val accentHex = when (mode) {
                MGarmacPerformanceMode.POWER_SAVE -> "#22E58B"
                MGarmacPerformanceMode.BALANCED -> "#38BDF8"
                MGarmacPerformanceMode.PERFORMANCE -> "#FFB020"
            }
            tv.setTextColor(if (active) Color.parseColor(accentHex) else Color.parseColor("#9FB4CC"))
            tv.background = if (active) {
                GradientDrawable().apply {
                    cornerRadius = dp(11).toFloat()
                    setColor(Color.parseColor(accentHex.replace("#", "#33")))
                    setStroke(dp(1), Color.parseColor(accentHex))
                }
            } else null
        }

        val audioOn = SystemArmacoEngine.state.value.isEnabled && SystemArmacoEngine.state.value.isServiceRunning
        audioToggleLabel?.text = if (audioOn) "Audio ON" else "Audio OFF"
        audioToggleLabel?.setTextColor(if (audioOn) Color.parseColor("#22E58B") else Color.parseColor("#9FB4CC"))

        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val muted = (am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 1) == 0
        muteToggleLabel?.text = if (muted) "Unmute" else "Mute"
        muteToggleLabel?.setTextColor(if (muted) Color.parseColor("#FB7185") else Color.parseColor("#FFB020"))
    }

    private fun makeHeaderPill(label: String, colorHex: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(colorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(38)
            minHeight = dp(34)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#1FFFFFFF"))
                setStroke(dp(1), Color.parseColor(colorHex.replace("#", "#55")))
            }
            setOnClickListener { onClick() }
        }

    private fun makeVitalCell(label: String, value: String, colorHex: String): Pair<LinearLayout, TextView> {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val valTv = TextView(this).apply {
            text = value
            setTextColor(Color.parseColor(colorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        val lblTv = TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#7D95B2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        box.addView(valTv)
        box.addView(lblTv)
        return box to valTv
    }

    private fun makeActionButton(label: String, colorHex: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.parseColor(colorHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(13).toFloat()
                setColor(Color.parseColor("#14FFFFFF"))
                setStroke(dp(1), Color.parseColor(colorHex.replace("#", "#44")))
            }
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        const val ACTION_START = "com.tigerbeats.armaco.BOOST_BAR_START"
        const val ACTION_STOP = "com.tigerbeats.armaco.BOOST_BAR_STOP"
        const val ACTION_REFRESH_LAYOUT = "com.tigerbeats.armaco.BOOST_BAR_REFRESH"
        private const val CHANNEL_ID = "mgarmac_boost_bar_channel"
        private const val NOTIF_ID = 44092
    }
}
