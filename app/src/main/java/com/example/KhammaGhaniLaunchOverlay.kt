package com.example

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Checks whether system animator transitions are enabled on API 24–36+ devices.
 */
internal fun areAnimatorsEnabledCompat(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) > 0f
        } catch (_: Throwable) {
            true
        }
    }
}

/**
 * Single flagship theme-matched opening screen rendered at t = 0 ms directly inside MainActivity.
 * Visual architecture:
 * - Full-bleed dark obsidian stage tinted subtly (10%) with the active theme's window background
 * - Subtle full-bleed active theme hero artwork (24–28% visibility) with 3-stop radial vignette
 * - Stage 1 (0–900 ms): 2:1 isometric diamond grid, corner crosshairs, volumetric light prism beam,
 *   and slowly rotating concentric radial audio-meter tick ring
 * - Stage 2 (350–1250 ms): Circular brushed-chrome MG Crown emblem with 1.5dp chrome-accent rim,
 *   dual-tone left/right outer aura, and sweeping metallic specular glint
 * - Stage 3 (680–1600 ms): Metallic gradient "TIGERBEATS" wordmark & "MGarmac-o EDITION" subtitle
 * - Stage 4 (450–2400 ms): Borderless 3-layer Hanning-windowed cubic-Bezier liquid acoustic wave
 *   (zero dark card, zero rectangular border)
 *
 * Zero heap allocations occur inside onDraw() — all Paint, Path, Shader, Matrix, RectF, and sample
 * buffers are pre-allocated in fields or onSizeChanged() for locked 60–120 FPS rendering.
 */
@SuppressLint("ViewConstructor")
class KhammaGhaniLaunchOverlay(
    context: Context,
    private val themeSpec: LiquidThemePalette.Spec,
    private val onSkipRequested: () -> Unit,
    private val onRetryRequested: (() -> Unit)? = null
) : FrameLayout(context) {

    private val primaryColor: Int = themeSpec.accentColor
    private val secondaryColor: Int = themeSpec.secondaryAccentColor
    private val deepStageColor: Int = computeDeepStageColor(themeSpec)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stageView: FlagshipStageView
    private val innerContent: FrameLayout
    private val bottomArea: LinearLayout
    private val statusLabel: TextView
    private val percentLabel: TextView
    private val progressTrack: HairlineProgressView
    private val recoveryRow: LinearLayout
    private val reloadBtn: TextView
    private val openNowBtn: TextView

    private var currentProgress: Float = 0.04f
    private var progressAnimator: ValueAnimator? = null
    private var introAnimator: ValueAnimator? = null
    private var ambientAnimator: ValueAnimator? = null
    private var released = false
    private var allowTapSkip = false
    private var errorShown = false

    private val allowSkipRunnable = Runnable { allowTapSkip = true }
    private val slowLoadRecoveryRunnable = Runnable {
        if (!released && !errorShown && currentProgress < 0.99f) {
            statusLabel.text = "Taking longer than usual — reload or enter now"
            statusLabel.setTextColor(Color.parseColor("#FDE68A"))
            showRecoveryControls()
        }
    }

    init {
        isClickable = true
        isFocusable = true
        setBackgroundColor(deepStageColor)

        val displayTypeface = loadFontSafe(R.font.space_grotesk, Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
        val subtitleTypeface = loadFontSafe(R.font.space_grotesk, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL))
        val monoTypeface = loadFontSafe(R.font.jetbrains_mono, Typeface.MONOSPACE)

        // Full-bleed edge-to-edge flagship canvas stage (behind status & navigation bars)
        stageView = FlagshipStageView(
            context = context,
            spec = themeSpec,
            deepStageColor = deepStageColor,
            wordmarkTypeface = displayTypeface,
            subtitleTypeface = subtitleTypeface
        ).apply {
            contentDescription = "TigerBeats Studio flagship opening stage"
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(stageView)

        // Safe inset-padded overlay chrome (SKIP button + minimal borderless bottom status/recovery)
        innerContent = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setPadding(dp(20), dp(14), dp(20), dp(20))
        }

        // Top-right accessible 48dp SKIP control (discreet glass pill matching active theme rim)
        val skipBtn = TextView(context).apply {
            text = "SKIP ›"
            typeface = displayTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.14f
            gravity = Gravity.CENTER
            contentDescription = "Skip launch intro"
            minimumHeight = dp(48)
            minimumWidth = dp(72)
            setPadding(dp(16), 0, dp(16), 0)
            setTextColor(Color.argb(230, 241, 245, 249))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(Color.argb(92, 6, 8, 14))
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryColor, 118))
            }
            layoutParams = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                dp(48),
                Gravity.TOP or Gravity.END
            )
            setOnClickListener { triggerSkip() }
        }
        innerContent.addView(skipBtn)

        // Minimal borderless bottom status area (NO card, NO box, NO heavy border)
        bottomArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
            setPadding(dp(10), 0, dp(10), dp(6))
        }

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        statusLabel = TextView(context).apply {
            text = "Starting TigerBeats Studio…"
            typeface = monoTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            setTextColor(Color.argb(196, 226, 232, 240))
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        percentLabel = TextView(context).apply {
            text = "4%"
            typeface = monoTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.06f
            setTextColor(ColorUtils.setAlphaComponent(secondaryColor, 235))
        }
        statusRow.addView(statusLabel)
        statusRow.addView(percentLabel)

        progressTrack = HairlineProgressView(
            context = context,
            startColor = primaryColor,
            endColor = secondaryColor
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(3)
            )
        }

        // Real recovery bar shown automatically only if loading stalls (>5.5s) or hits a WebView error
        recoveryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            alpha = 0f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        reloadBtn = TextView(context).apply {
            text = "RELOAD STUDIO"
            typeface = displayTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            setTextColor(Color.parseColor("#04101F"))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(primaryColor)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(8) }
            setOnClickListener {
                errorShown = false
                hideRecoveryControls()
                statusLabel.text = "Reloading Studio…"
                statusLabel.setTextColor(Color.argb(196, 226, 232, 240))
                setProgressImmediate(0.10f)
                onRetryRequested?.invoke()
                mainHandler.removeCallbacks(slowLoadRecoveryRunnable)
                mainHandler.postDelayed(slowLoadRecoveryRunnable, 4500L)
            }
        }
        openNowBtn = TextView(context).apply {
            text = "OPEN NOW"
            typeface = displayTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            setTextColor(Color.parseColor("#F8FAFC"))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.argb(140, 14, 18, 28))
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryColor, 150))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener { triggerSkip() }
        }
        recoveryRow.addView(reloadBtn)
        recoveryRow.addView(openNowBtn)

        bottomArea.addView(statusRow)
        bottomArea.addView(progressTrack)
        bottomArea.addView(recoveryRow)
        innerContent.addView(bottomArea)
        addView(innerContent)

        // Apply safe insets only to chrome so stage fills behind bars & cutouts on API 24–36+
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            innerContent.setPadding(
                safe.left + dp(20),
                safe.top + dp(12),
                safe.right + dp(20),
                safe.bottom + dp(18)
            )
            insets
        }
        setOnClickListener {
            if (allowTapSkip) triggerSkip()
        }

        // Decode active theme backdrop and circular brushed-chrome MG Crown emblem asynchronously
        decodeHeroBackdropAsync()
        decodeMetallicCrestAsync()

        // Start 4-stage flagship choreography (or settle immediately under reduced motion)
        startChoreography()
        setProgressImmediate(0.04f)
        mainHandler.postDelayed(allowSkipRunnable, 200L)
        mainHandler.postDelayed(slowLoadRecoveryRunnable, 4500L)
    }

    private fun startChoreography() {
        if (!areAnimatorsEnabledCompat(context)) {
            stageView.introMs = INTRO_TOTAL_MS
            stageView.ambientPhase = 0.18f
            stageView.invalidate()
            return
        }

        introAnimator = ValueAnimator.ofFloat(0f, INTRO_TOTAL_MS).apply {
            duration = INTRO_TOTAL_MS.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                stageView.introMs = anim.animatedValue as Float
            }
            start()
        }

        ambientAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 4600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                stageView.ambientPhase = anim.animatedValue as Float
                stageView.invalidate()
            }
            start()
        }
    }

    /** Updates the loading progress line and stage label from real Chromium/Studio boot milestones. */
    fun updateLoadProgress(percent: Int, stageText: String) {
        if (released) return
        val clamped = percent.coerceIn(0, 100) / 100f
        if (!errorShown) {
            statusLabel.text = stageText
            statusLabel.setTextColor(Color.argb(196, 226, 232, 240))
        }
        if (clamped >= 1f) {
            mainHandler.removeCallbacks(slowLoadRecoveryRunnable)
            hideRecoveryControls()
        }
        if (clamped <= currentProgress && clamped < 1f) return
        progressAnimator?.cancel()
        if (!areAnimatorsEnabledCompat(context)) {
            setProgressImmediate(clamped)
            return
        }
        progressAnimator = ValueAnimator.ofFloat(currentProgress, clamped).apply {
            duration = if (clamped >= 1f) 140L else 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                setProgressImmediate(anim.animatedValue as Float)
            }
            start()
        }
    }

    /** Displays a genuine main-frame loading error with actionable Reload / Open Now buttons. */
    fun showLoadError(message: String) {
        if (released) return
        errorShown = true
        mainHandler.removeCallbacks(slowLoadRecoveryRunnable)
        statusLabel.text = message.take(96)
        statusLabel.setTextColor(Color.parseColor("#FCA5A5"))
        showRecoveryControls()
    }

    private fun setProgressImmediate(p: Float) {
        currentProgress = p.coerceIn(0f, 1f)
        progressTrack.progress = currentProgress
        stageView.bootProgress = currentProgress
        percentLabel.text = "${(currentProgress * 100f).toInt().coerceIn(0, 100)}%"
    }

    private fun showRecoveryControls() {
        if (recoveryRow.visibility == View.VISIBLE) return
        recoveryRow.visibility = View.VISIBLE
        if (areAnimatorsEnabledCompat(context)) {
            recoveryRow.animate().alpha(1f).setDuration(200L).start()
        } else {
            recoveryRow.alpha = 1f
        }
    }

    private fun hideRecoveryControls() {
        recoveryRow.animate().cancel()
        recoveryRow.alpha = 0f
        recoveryRow.visibility = View.GONE
    }

    private fun decodeMetallicCrestAsync() {
        Thread {
            val bmp = try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = 1
                }
                BitmapFactory.decodeResource(resources, R.drawable.ic_metallic_mg_crest, opts)
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                mainHandler.post {
                    if (!released) {
                        stageView.setCrestBitmap(bmp)
                    } else {
                        runCatching { bmp.recycle() }
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun decodeHeroBackdropAsync() {
        val resId = when (themeSpec.id) {
            "obsidian-fury-armaco" -> R.drawable.img_lambo_aurora_uhd_master_1797129485244
            "dark" -> R.drawable.img_bg_obsidian_studio_uhd_1797128053030
            "gold" -> R.drawable.img_royal_gold_heritage_1796756535640
            "violet" -> R.drawable.img_bg_aurora_waterfall_uhd_1797128054177
            "light" -> R.drawable.creamy_pink_mix_1797838836859
            else -> R.drawable.img_lambo_aurora_uhd_master_1797129485244
        }
        Thread {
            val bmp = try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inSampleSize = 2
                }
                BitmapFactory.decodeResource(resources, resId, opts)
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                mainHandler.post {
                    if (!released) {
                        stageView.setBackdropBitmap(bmp)
                    } else {
                        runCatching { bmp.recycle() }
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun triggerSkip() {
        if (released) return
        onSkipRequested()
    }

    fun cancelAndCleanup() {
        if (released) return
        released = true
        mainHandler.removeCallbacksAndMessages(null)
        progressAnimator?.cancel()
        progressAnimator = null
        introAnimator?.cancel()
        introAnimator = null
        ambientAnimator?.cancel()
        ambientAnimator = null
        animate().cancel()
        recoveryRow.animate().cancel()
        innerContent.animate().cancel()
        stageView.releaseBitmaps()
    }

    override fun onDetachedFromWindow() {
        cancelAndCleanup()
        super.onDetachedFromWindow()
    }

    private fun loadFontSafe(resId: Int, fallback: Typeface?): Typeface {
        return try {
            ResourcesCompat.getFont(context, resId) ?: fallback ?: Typeface.DEFAULT
        } catch (_: Throwable) {
            fallback ?: Typeface.DEFAULT
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun computeDeepStageColor(spec: LiquidThemePalette.Spec): Int {
        val tintBase = if (spec.isLightSystemBars) Color.parseColor("#1D0812") else spec.windowBgColor
        return ColorUtils.blendARGB(Color.BLACK, tintBase, 0.10f)
    }

    /**
     * Minimalist borderless hairline progress bar tinted with the active theme gradient.
     */
    private class HairlineProgressView(
        context: Context,
        private val startColor: Int,
        private val endColor: Int
    ) : View(context) {

        var progress: Float = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(46, 255, 255, 255)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val trackRect = RectF()
        private val fillRect = RectF()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val wf = w.toFloat()
            val hf = h.toFloat()
            trackRect.set(0f, 0f, wf, hf)
            fillPaint.shader = LinearGradient(
                0f, 0f, wf, 0f,
                intArrayOf(startColor, Color.WHITE, endColor),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h * 0.5f
            canvas.drawRoundRect(trackRect, r, r, trackPaint)
            val fillW = (w * progress).coerceAtLeast(if (progress > 0f) h else 0f)
            if (fillW > 0f) {
                fillRect.set(0f, 0f, fillW, h)
                canvas.drawRoundRect(fillRect, r, r, fillPaint)
            }
        }
    }

    /**
     * Unified GPU-accelerated flagship opening canvas with ZERO object allocations in onDraw().
     */
    private class FlagshipStageView(
        context: Context,
        spec: LiquidThemePalette.Spec,
        private val deepStageColor: Int,
        wordmarkTypeface: Typeface,
        subtitleTypeface: Typeface
    ) : View(context) {

        var introMs: Float = 0f
        var ambientPhase: Float = 0f
        var bootProgress: Float = 0f

        private val accentColor: Int = spec.accentColor
        private val secondaryColor: Int = spec.secondaryAccentColor
        private val midBlendColor: Int = ColorUtils.blendARGB(accentColor, secondaryColor, 0.5f)
        private val density: Float = resources.displayMetrics.density

        // Bitmaps (decoded off the UI thread, recycled in releaseBitmaps)
        private var backdropBmp: Bitmap? = null
        private var crestBmp: Bitmap? = null

        // Pre-allocated Paints
        private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val isoGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.85f * density
        }
        private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.1f * density
        }
        private val beamAuraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val beamCorePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val floorGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val orbitRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.0f * density
        }
        private val minorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 0.9f * density
            color = Color.argb(145, 226, 232, 240)
        }
        private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.6f * density
            color = Color.argb(215, 248, 250, 252)
        }
        private val auraLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val auraRightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val crestPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val crestRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val wordmarkHaloPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = wordmarkTypeface
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.20f
            color = Color.argb(190, 0, 0, 0)
            style = Paint.Style.STROKE
            strokeWidth = 6f * density
        }
        private val wordmarkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = wordmarkTypeface
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.20f
        }
        private val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = subtitleTypeface
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.22f
            color = Color.argb(218, 214, 223, 235)
        }

        // Borderless 3-layer liquid acoustic wave paints
        private val waveFillAPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val waveFillBPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val waveGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 3.8f * density
        }
        private val wavePrimaryStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.6f * density
        }
        private val waveSecondaryStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 1.0f * density
        }
        private val waveAxisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.0f * density
        }

        // Pre-allocated geometry & coordinate buffers (zero allocations in onDraw)
        private val backdropDstRect = RectF()
        private val emblemRect = RectF()
        private val beamAuraRect = RectF()
        private val beamCoreRect = RectF()
        private val floorGlowRect = RectF()
        private val emblemClipPath = Path()
        private val isoGridPath = Path()
        private val crosshairPath = Path()
        private val waveFillPathA = Path()
        private val waveFillPathB = Path()
        private val waveStrokeUpperA = Path()
        private val waveStrokeLowerA = Path()
        private val waveStrokeUpperB = Path()
        private val waveStrokeLowerB = Path()
        private val sheenMatrix = Matrix()
        private var sheenShader: LinearGradient? = null

        private val minorTicksPts = FloatArray(MINOR_TICK_COUNT * 4)
        private val majorTicksPts = FloatArray(MAJOR_TICK_COUNT * 4)

        // Pre-allocated acoustic wave sample arrays
        private val waveSampleCount = WAVE_SAMPLES
        private val waveX = FloatArray(WAVE_SAMPLES)
        private val waveT = FloatArray(WAVE_SAMPLES)
        private val waveHanning = FloatArray(WAVE_SAMPLES)
        private val waveUpperYA = FloatArray(WAVE_SAMPLES)
        private val waveLowerYA = FloatArray(WAVE_SAMPLES)
        private val waveUpperYB = FloatArray(WAVE_SAMPLES)
        private val waveLowerYB = FloatArray(WAVE_SAMPLES)

        // Cached layout metrics updated strictly in onSizeChanged()
        private var viewW: Float = 0f
        private var viewH: Float = 0f
        private var stageCx: Float = 0f
        private var stageCy: Float = 0f
        private var emblemR: Float = 0f
        private var tickRingR: Float = 0f
        private var wordmarkY: Float = 0f
        private var subtitleY: Float = 0f
        private var waveCenterY: Float = 0f
        private var waveLeft: Float = 0f
        private var waveRight: Float = 0f
        private var waveMaxAmp: Float = 0f
        private var sheenTravelW: Float = 0f
        private var backdropBaseDstW: Float = 0f
        private var backdropBaseDstH: Float = 0f
        private var hasBackdropMetrics: Boolean = false

        fun setBackdropBitmap(bmp: Bitmap) {
            backdropBmp = bmp
            updateBackdropBaseMetrics()
            invalidate()
        }

        fun setCrestBitmap(bmp: Bitmap) {
            crestBmp = bmp
            invalidate()
        }

        fun releaseBitmaps() {
            val oldBg = backdropBmp
            backdropBmp = null
            if (oldBg != null && !oldBg.isRecycled) runCatching { oldBg.recycle() }
            val oldCrest = crestBmp
            crestBmp = null
            if (oldCrest != null && !oldCrest.isRecycled) runCatching { oldCrest.recycle() }
            hasBackdropMetrics = false
        }

        private fun updateBackdropBaseMetrics() {
            val bmp = backdropBmp
            if (bmp == null || bmp.isRecycled || viewW <= 0f || viewH <= 0f) {
                hasBackdropMetrics = false
                return
            }
            val bmpRatio = bmp.width.toFloat() / max(1, bmp.height).toFloat()
            val viewRatio = viewW / viewH
            if (bmpRatio > viewRatio) {
                backdropBaseDstH = viewH
                backdropBaseDstW = viewH * bmpRatio
            } else {
                backdropBaseDstW = viewW
                backdropBaseDstH = viewW / bmpRatio
            }
            hasBackdropMetrics = true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return

            viewW = w.toFloat()
            viewH = h.toFloat()
            val minDim = min(viewW, viewH)
            stageCx = viewW * 0.5f
            stageCy = viewH * 0.445f

            // Circular emblem sizing balanced to match the specimen across phones, foldables, and tablets
            emblemR = min(minDim * 0.255f, 118f * density).coerceAtLeast(72f * density)
            tickRingR = emblemR * 1.44f
            emblemRect.set(stageCx - emblemR, stageCy - emblemR, stageCx + emblemR, stageCy + emblemR)
            emblemClipPath.reset()
            emblemClipPath.addCircle(stageCx, stageCy, emblemR, Path.Direction.CW)

            // Wordmark & subtitle placement cleanly underneath the circular emblem
            val wordmarkSizePx = (minDim * 0.088f).coerceIn(26f * density, 40f * density)
            wordmarkPaint.textSize = wordmarkSizePx
            wordmarkHaloPaint.textSize = wordmarkSizePx
            subtitlePaint.textSize = (wordmarkSizePx * 0.34f).coerceIn(10.5f * density, 14f * density)

            val wordmarkGap = max(emblemR * 0.34f, 34f * density)
            wordmarkY = stageCy + emblemR + wordmarkGap - (wordmarkPaint.ascent() * 0.5f)
            subtitleY = wordmarkY + (subtitlePaint.textSize * 1.85f)

            // Borderless 3-layer liquid acoustic wave placement below subtitle
            val waveAvailH = (viewH - subtitleY - 46f * density).coerceAtLeast(64f * density)
            waveCenterY = subtitleY + waveAvailH * 0.44f
            val waveSpan = min(viewW * 0.88f, 440f * density)
            waveLeft = stageCx - waveSpan * 0.5f
            waveRight = stageCx + waveSpan * 0.5f
            waveMaxAmp = (min(waveAvailH * 0.30f, 36f * density)).coerceAtLeast(22f * density)

            // Precompute wave horizontal coordinates and Hanning window envelope (exact 0 at edges)
            val denom = (waveSampleCount - 1).toFloat()
            for (i in 0 until waveSampleCount) {
                val t = i.toFloat() / denom
                waveT[i] = t
                waveX[i] = waveLeft + t * waveSpan
                val hann = 0.5 - 0.5 * cos(2.0 * PI * t)
                // Taper slightly sharper near outer tips so tails glide smoothly into zero
                waveHanning[i] = hann.pow(1.35).toFloat()
            }

            // 3-stop radial vignette over active theme backdrop
            vignettePaint.shader = RadialGradient(
                stageCx, stageCy * 0.90f, max(viewW, viewH) * 0.66f,
                intArrayOf(
                    Color.argb(72, 0, 0, 0),
                    Color.argb(214, 0, 0, 0),
                    Color.BLACK
                ),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )

            // 2:1 isometric 3D diamond grid centered around emblem stage
            buildIsometricGrid(stageCx, stageCy, minDim)
            isoGridPaint.shader = LinearGradient(
                stageCx - minDim * 0.52f, stageCy,
                stageCx + minDim * 0.52f, stageCy,
                intArrayOf(
                    Color.TRANSPARENT,
                    ColorUtils.setAlphaComponent(accentColor, 155),
                    ColorUtils.setAlphaComponent(midBlendColor, 95),
                    ColorUtils.setAlphaComponent(secondaryColor, 155),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.24f, 0.5f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
            crosshairPaint.shader = LinearGradient(
                stageCx - tickRingR * 1.15f, stageCy,
                stageCx + tickRingR * 1.15f, stageCy,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 165),
                    Color.argb(140, 255, 255, 255),
                    ColorUtils.setAlphaComponent(secondaryColor, 165)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            // Rising volumetric vertical light prism beam passing cleanly through center axis
            val beamHalfAura = emblemR * 0.72f
            val beamHalfCore = emblemR * 0.08f
            val beamTop = (stageCy - tickRingR * 1.48f).coerceAtLeast(0f)
            val beamBot = (stageCy + emblemR * 1.38f).coerceAtMost(viewH)
            beamAuraRect.set(stageCx - beamHalfAura, beamTop, stageCx + beamHalfAura, beamBot)
            beamCoreRect.set(stageCx - beamHalfCore, beamTop, stageCx + beamHalfCore, beamBot)
            beamAuraPaint.shader = LinearGradient(
                stageCx - beamHalfAura, stageCy,
                stageCx + beamHalfAura, stageCy,
                intArrayOf(
                    Color.TRANSPARENT,
                    ColorUtils.setAlphaComponent(accentColor, 86),
                    Color.argb(115, 255, 255, 255),
                    ColorUtils.setAlphaComponent(secondaryColor, 86),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.30f, 0.5f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
            beamCorePaint.shader = LinearGradient(
                stageCx, beamTop,
                stageCx, beamBot,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(175, 255, 255, 255),
                    Color.argb(235, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.35f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            floorGlowRect.set(-emblemR * 1.45f, -emblemR * 0.32f, emblemR * 1.45f, emblemR * 0.32f)
            floorGlowPaint.shader = RadialGradient(
                0f, 0f, emblemR * 1.45f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(midBlendColor, 120),
                    ColorUtils.setAlphaComponent(accentColor, 44),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            // Concentric radial audio-meter tick ring geometry (centered around origin for zero-alloc rotate)
            buildRadialTicks(tickRingR)
            orbitRingPaint.shader = LinearGradient(
                -tickRingR, 0f, tickRingR, 0f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 155),
                    Color.argb(120, 255, 255, 255),
                    ColorUtils.setAlphaComponent(secondaryColor, 155)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            // Dual-tone outer aura around circular MG Crown emblem (left = accent, right = secondary)
            val auraR = emblemR * 1.46f
            auraLeftPaint.shader = RadialGradient(
                stageCx - emblemR * 0.48f, stageCy + emblemR * 0.06f, auraR,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 138),
                    ColorUtils.setAlphaComponent(accentColor, 44),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP
            )
            auraRightPaint.shader = RadialGradient(
                stageCx + emblemR * 0.48f, stageCy + emblemR * 0.06f, auraR,
                intArrayOf(
                    ColorUtils.setAlphaComponent(secondaryColor, 138),
                    ColorUtils.setAlphaComponent(secondaryColor, 44),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP
            )

            // Crisp 1.5dp chrome-accent rim around circular emblem
            crestRimPaint.shader = LinearGradient(
                stageCx - emblemR, stageCy - emblemR * 0.3f,
                stageCx + emblemR, stageCy + emblemR * 0.3f,
                intArrayOf(
                    accentColor,
                    Color.argb(245, 240, 248, 255),
                    secondaryColor
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            // Diagonal metallic sheen sweeping across emblem circle
            sheenTravelW = emblemR * 3.4f
            sheenShader = LinearGradient(
                -emblemR * 0.42f, -emblemR * 0.4f,
                emblemR * 0.42f, emblemR * 0.4f,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(86, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            sheenPaint.shader = sheenShader

            // Metallic horizontal wordmark gradient: accent -> white -> secondary
            val wordHalfW = max(wordmarkPaint.measureText(WORDMARK) * 0.52f, 96f * density)
            wordmarkPaint.shader = LinearGradient(
                stageCx - wordHalfW, wordmarkY,
                stageCx + wordHalfW, wordmarkY,
                intArrayOf(
                    ColorUtils.blendARGB(accentColor, Color.WHITE, 0.34f),
                    Color.WHITE,
                    ColorUtils.blendARGB(secondaryColor, Color.WHITE, 0.34f)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )

            // Borderless 3-layer liquid acoustic wave horizontal theme gradients
            waveFillAPaint.shader = LinearGradient(
                waveLeft, waveCenterY, waveRight, waveCenterY,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 0),
                    ColorUtils.setAlphaComponent(accentColor, 118),
                    ColorUtils.setAlphaComponent(ColorUtils.blendARGB(accentColor, Color.WHITE, 0.42f), 112),
                    ColorUtils.setAlphaComponent(ColorUtils.blendARGB(secondaryColor, Color.WHITE, 0.38f), 108),
                    ColorUtils.setAlphaComponent(secondaryColor, 116),
                    ColorUtils.setAlphaComponent(secondaryColor, 0)
                ),
                floatArrayOf(0f, 0.22f, 0.44f, 0.58f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
            waveFillBPaint.shader = LinearGradient(
                waveLeft, waveCenterY, waveRight, waveCenterY,
                intArrayOf(
                    ColorUtils.setAlphaComponent(secondaryColor, 0),
                    ColorUtils.setAlphaComponent(accentColor, 82),
                    ColorUtils.setAlphaComponent(Color.WHITE, 78),
                    ColorUtils.setAlphaComponent(secondaryColor, 82),
                    ColorUtils.setAlphaComponent(accentColor, 0)
                ),
                floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            waveGlowPaint.shader = LinearGradient(
                waveLeft, waveCenterY, waveRight, waveCenterY,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 0),
                    ColorUtils.setAlphaComponent(accentColor, 95),
                    ColorUtils.setAlphaComponent(midBlendColor, 90),
                    ColorUtils.setAlphaComponent(secondaryColor, 95),
                    ColorUtils.setAlphaComponent(secondaryColor, 0)
                ),
                floatArrayOf(0f, 0.2f, 0.5f, 0.8f, 1f),
                Shader.TileMode.CLAMP
            )
            wavePrimaryStrokePaint.shader = LinearGradient(
                waveLeft, waveCenterY, waveRight, waveCenterY,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 0),
                    ColorUtils.blendARGB(accentColor, Color.WHITE, 0.28f),
                    Color.WHITE,
                    ColorUtils.blendARGB(secondaryColor, Color.WHITE, 0.28f),
                    ColorUtils.setAlphaComponent(secondaryColor, 0)
                ),
                floatArrayOf(0f, 0.18f, 0.5f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
            waveSecondaryStrokePaint.shader = LinearGradient(
                waveLeft, waveCenterY, waveRight, waveCenterY,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentColor, 0),
                    ColorUtils.setAlphaComponent(accentColor, 185),
                    Color.argb(215, 255, 255, 255),
                    ColorUtils.setAlphaComponent(secondaryColor, 185),
                    ColorUtils.setAlphaComponent(secondaryColor, 0)
                ),
                floatArrayOf(0f, 0.24f, 0.5f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
            waveAxisPaint.shader = LinearGradient(
                waveLeft, waveCenterY, waveRight, waveCenterY,
                intArrayOf(
                    Color.TRANSPARENT,
                    ColorUtils.setAlphaComponent(accentColor, 130),
                    Color.argb(165, 255, 255, 255),
                    ColorUtils.setAlphaComponent(secondaryColor, 130),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.2f, 0.5f, 0.8f, 1f),
                Shader.TileMode.CLAMP
            )

            updateBackdropBaseMetrics()
        }

        private fun buildIsometricGrid(cx: Float, cy: Float, minDim: Float) {
            isoGridPath.reset()
            // 2:1 isometric diamond lattice around emblem stage
            val halfW = minDim * 0.56f
            val halfH = halfW * 0.5f
            val steps = 8
            val dx = (halfW * 2f) / steps
            val dy = (halfH * 2f) / steps
            for (i in 0..steps) {
                val u = i - steps * 0.5f
                // SE-trending lines (slope +0.5)
                val x0 = cx - halfW * 0.5f + u * dx * 0.5f
                val y0 = cy - halfH * 0.5f - u * dy * 0.5f
                isoGridPath.moveTo(x0, y0)
                isoGridPath.lineTo(x0 + halfW, y0 + halfH)

                // NE-trending lines (slope -0.5)
                val x1 = cx - halfW * 0.5f + u * dx * 0.5f
                val y1 = cy + halfH * 0.5f + u * dy * 0.5f
                isoGridPath.moveTo(x1, y1)
                isoGridPath.lineTo(x1 + halfW, y1 - halfH)
            }

            // Geometric corner crosshair ticks around outer tick ring
            crosshairPath.reset()
            val cr = tickRingR * 1.12f
            val tickLen = 14f * density
            val corners = 4
            for (c in 0 until corners) {
                val angle = (c * 90.0 + 45.0) * PI / 180.0
                val ax = cx + cos(angle).toFloat() * cr
                val ay = cy + sin(angle).toFloat() * cr
                crosshairPath.moveTo(ax - tickLen * 0.5f, ay)
                crosshairPath.lineTo(ax + tickLen * 0.5f, ay)
                crosshairPath.moveTo(ax, ay - tickLen * 0.5f)
                crosshairPath.lineTo(ax, ay + tickLen * 0.5f)
            }
        }

        private fun buildRadialTicks(radius: Float) {
            val minorIn = radius - 3.5f * density
            val minorOut = radius + 4.5f * density
            for (i in 0 until MINOR_TICK_COUNT) {
                val angle = (i.toDouble() / MINOR_TICK_COUNT.toDouble()) * 2.0 * PI
                val ca = cos(angle).toFloat()
                val sa = sin(angle).toFloat()
                val idx = i * 4
                minorTicksPts[idx] = ca * minorIn
                minorTicksPts[idx + 1] = sa * minorIn
                minorTicksPts[idx + 2] = ca * minorOut
                minorTicksPts[idx + 3] = sa * minorOut
            }

            val majorIn = radius - 9.5f * density
            val majorOut = radius + 12.5f * density
            for (i in 0 until MAJOR_TICK_COUNT) {
                val angle = (i.toDouble() / MAJOR_TICK_COUNT.toDouble()) * 2.0 * PI
                val ca = cos(angle).toFloat()
                val sa = sin(angle).toFloat()
                val idx = i * 4
                majorTicksPts[idx] = ca * majorIn
                majorTicksPts[idx + 1] = sa * majorIn
                majorTicksPts[idx + 2] = ca * majorOut
                majorTicksPts[idx + 3] = sa * majorOut
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (viewW <= 0f || viewH <= 0f) return

            // Pure obsidian deep stage base tinted subtly with active theme
            canvas.drawColor(deepStageColor)

            // Normalized choreography progress values (4-stage timeline)
            val t = introMs
            val bgReveal = easeOutCubic(norm(t, 0f, 600f))
            val stageReveal = easeOutCubic(norm(t, 0f, 900f))
            val prismReveal = easeOutCubic(norm(t, 120f, 880f))
            val emblemReveal = easeOutBack(norm(t, 350f, 1200f))
            val emblemAlpha = easeOutCubic(norm(t, 350f, 920f))
            val textReveal = easeOutCubic(norm(t, 680f, 1520f))
            val waveReveal = easeOutCubic(norm(t, 450f, 1450f))
            val impulse = (1f - easeOutCubic(norm(t, 450f, 1650f))) * sin(norm(t, 450f, 1650f) * PI).toFloat()
            val continuousPhase = ambientPhase * (2.0 * PI).toFloat()

            // 1. Subtle active theme backdrop (~26% peak visibility, 1.05 -> 1.00 slow breathe) + 3-stop radial vignette
            val bgBmp = backdropBmp
            if (bgBmp != null && !bgBmp.isRecycled && hasBackdropMetrics) {
                val breathe = 1.0f + 0.05f * (1f - bgReveal) + 0.008f * sin(continuousPhase)
                val dstW = backdropBaseDstW * breathe
                val dstH = backdropBaseDstH * breathe
                val left = (viewW - dstW) * 0.5f
                val top = (viewH - dstH) * 0.24f
                backdropDstRect.set(left, top, left + dstW, top + dstH)
                backdropPaint.alpha = (66f * bgReveal).toInt().coerceIn(0, 72)
                canvas.drawBitmap(bgBmp, null, backdropDstRect, backdropPaint)
                canvas.drawRect(0f, 0f, viewW, viewH, vignettePaint)
            }

            // 2. Stage 1: 2:1 Isometric 3D diamond grid + corner crosshairs
            if (stageReveal > 0.01f) {
                isoGridPaint.alpha = (112f * stageReveal).toInt().coerceIn(0, 255)
                crosshairPaint.alpha = (128f * stageReveal).toInt().coerceIn(0, 255)
                val gridScale = 0.92f + 0.08f * stageReveal
                canvas.save()
                canvas.scale(gridScale, gridScale, stageCx, stageCy)
                canvas.drawPath(isoGridPath, isoGridPaint)
                canvas.drawPath(crosshairPath, crosshairPaint)
                canvas.restore()
            }

            // 3. Stage 1: Rising volumetric vertical light prism beam & floor reflection
            if (prismReveal > 0.01f) {
                val pulse = 0.90f + 0.10f * sin(continuousPhase)
                beamAuraPaint.alpha = (178f * prismReveal * pulse).toInt().coerceIn(0, 255)
                beamCorePaint.alpha = (192f * prismReveal * pulse).toInt().coerceIn(0, 255)
                canvas.drawRect(beamAuraRect, beamAuraPaint)
                canvas.drawRect(beamCoreRect, beamCorePaint)

                floorGlowPaint.alpha = (156f * prismReveal).toInt().coerceIn(0, 255)
                canvas.save()
                canvas.translate(stageCx, stageCy + emblemR * 0.96f)
                canvas.drawOval(floorGlowRect, floorGlowPaint)
                canvas.restore()
            }

            // 4. Stage 1: Precision concentric radial audio-meter tick ring (slowly rotating)
            if (stageReveal > 0.01f) {
                val ringScale = 0.86f + 0.14f * stageReveal
                val rotationDeg = ambientPhase * 22f + (1f - stageReveal) * -14f
                canvas.save()
                canvas.translate(stageCx, stageCy)
                canvas.rotate(rotationDeg)
                canvas.scale(ringScale, ringScale)
                orbitRingPaint.alpha = (118f * stageReveal).toInt().coerceIn(0, 255)
                canvas.drawCircle(0f, 0f, tickRingR, orbitRingPaint)
                minorTickPaint.alpha = (145f * stageReveal).toInt().coerceIn(0, 255)
                majorTickPaint.alpha = (212f * stageReveal).toInt().coerceIn(0, 255)
                canvas.drawLines(minorTicksPts, minorTickPaint)
                canvas.drawLines(majorTicksPts, majorTickPaint)
                canvas.restore()
            }

            // 5. Stage 2: Circular MG Crown emblem with dual-tone outer aura & crisp 1.5dp chrome rim
            if (emblemAlpha > 0.01f) {
                val auraPulse = 0.92f + 0.08f * sin(continuousPhase)
                val auraAlpha = (182f * emblemAlpha * auraPulse).toInt().coerceIn(0, 255)
                auraLeftPaint.alpha = auraAlpha
                auraRightPaint.alpha = auraAlpha
                canvas.drawCircle(stageCx - emblemR * 0.30f, stageCy, emblemR * 1.48f, auraLeftPaint)
                canvas.drawCircle(stageCx + emblemR * 0.30f, stageCy, emblemR * 1.48f, auraRightPaint)

                val logoBmp = crestBmp
                val floatY = sin(continuousPhase) * (2.2f * density)
                val eScale = emblemReveal.coerceIn(0.6f, 1.08f)
                canvas.save()
                canvas.translate(0f, floatY)
                canvas.scale(eScale, eScale, stageCx, stageCy)

                if (logoBmp != null && !logoBmp.isRecycled) {
                    crestPaint.alpha = (255f * emblemAlpha).toInt().coerceIn(0, 255)
                    canvas.save()
                    canvas.clipPath(emblemClipPath)
                    canvas.drawBitmap(logoBmp, null, emblemRect, crestPaint)

                    // Subtle diagonal metallic sheen gliding across the brushed chrome emblem
                    val sheenOffset = ((ambientPhase * 1.45f) % 1.45f - 0.22f) * sheenTravelW - sheenTravelW * 0.5f
                    val ss = sheenShader
                    if (ss != null) {
                        sheenMatrix.setTranslate(stageCx + sheenOffset, stageCy)
                        ss.setLocalMatrix(sheenMatrix)
                        sheenPaint.alpha = (185f * emblemAlpha).toInt().coerceIn(0, 255)
                        canvas.drawRect(emblemRect, sheenPaint)
                    }
                    canvas.restore()
                }

                // Crisp 1.5dp theme-matched chrome-accent circular rim
                crestRimPaint.alpha = (242f * emblemAlpha).toInt().coerceIn(0, 255)
                canvas.drawCircle(stageCx, stageCy, emblemR - 0.75f * density, crestRimPaint)
                canvas.restore()
            }

            // 6. Stage 3: Metallic "TIGERBEATS" wordmark & "MGarmac-o EDITION" subtitle
            if (textReveal > 0.01f) {
                val slideY = (1f - textReveal) * (10f * density)
                val wmAlpha = (255f * textReveal).toInt().coerceIn(0, 255)
                wordmarkHaloPaint.alpha = (168f * textReveal).toInt().coerceIn(0, 255)
                wordmarkPaint.alpha = wmAlpha
                subtitlePaint.alpha = (218f * textReveal).toInt().coerceIn(0, 255)

                canvas.drawText(WORDMARK, stageCx, wordmarkY + slideY, wordmarkHaloPaint)
                canvas.drawText(WORDMARK, stageCx, wordmarkY + slideY, wordmarkPaint)
                canvas.drawText(SUBTITLE, stageCx, subtitleY + slideY * 0.8f, subtitlePaint)
            }

            // 7. Stage 4: Borderless 3-layer liquid acoustic wave (zero card, zero border box)
            if (waveReveal > 0.01f) {
                drawLiquidAcousticWave(canvas, waveReveal, impulse, continuousPhase)
            }
        }

        private fun drawLiquidAcousticWave(
            canvas: Canvas,
            reveal: Float,
            impulse: Float,
            continuousPhase: Float
        ) {
            val energy = (0.72f + 0.52f * impulse + 0.14f * bootProgress) * reveal
            val cy = waveCenterY
            val maxAmp = waveMaxAmp

            // Populate harmonic sample arrays (two phase-shifted layers for liquid silk interference)
            for (i in 0 until waveSampleCount) {
                val nt = waveT[i]
                val hann = waveHanning[i]
                val hA = (
                    0.50f * sin((nt * 6.0f * PI - continuousPhase * 2.0f).toDouble()).toFloat() +
                        0.32f * sin((nt * 12.0f * PI + continuousPhase * 3.0f).toDouble()).toFloat() +
                        0.18f * cos((nt * 18.0f * PI - continuousPhase * 1.0f).toDouble()).toFloat()
                    )
                val hB = (
                    0.46f * sin((nt * 5.0f * PI + continuousPhase * 2.0f + 1.1f).toDouble()).toFloat() +
                        0.36f * cos((nt * 10.0f * PI - continuousPhase * 2.0f + 0.6f).toDouble()).toFloat() +
                        0.18f * sin((nt * 16.0f * PI + continuousPhase * 4.0f).toDouble()).toFloat()
                    )
                val absA = (0.28f + 0.72f * kotlin.math.abs(hA)) * hann * maxAmp * energy
                val absB = (0.22f + 0.66f * kotlin.math.abs(hB)) * hann * maxAmp * energy * 0.88f

                waveUpperYA[i] = cy - absA
                waveLowerYA[i] = cy + absA
                waveUpperYB[i] = cy - absB
                waveLowerYB[i] = cy + absB
            }

            // Build smooth cubic-Bezier paths with zero allocations
            buildSmoothMirroredPaths(
                waveUpperYA, waveLowerYA, waveFillPathA, waveStrokeUpperA, waveStrokeLowerA
            )
            buildSmoothMirroredPaths(
                waveUpperYB, waveLowerYB, waveFillPathB, waveStrokeUpperB, waveStrokeLowerB
            )

            // Subtle fading center filament anchor
            waveAxisPaint.alpha = (118f * reveal).toInt().coerceIn(0, 255)
            canvas.drawLine(waveLeft, cy, waveRight, cy, waveAxisPaint)

            // Layer 1 & 2: Translucent mirrored silk fills (Hanning-tapered cleanly to zero at both tails)
            waveFillBPaint.alpha = (155f * reveal).toInt().coerceIn(0, 255)
            canvas.drawPath(waveFillPathB, waveFillBPaint)

            waveFillAPaint.alpha = (205f * reveal).toInt().coerceIn(0, 255)
            canvas.drawPath(waveFillPathA, waveFillAPaint)

            // Layer 3: GPU-accelerated luminous glow + 1.6dp primary stroke + 1.0dp counter-phase shimmer stroke
            waveGlowPaint.alpha = (112f * reveal).toInt().coerceIn(0, 255)
            canvas.drawPath(waveStrokeUpperA, waveGlowPaint)
            canvas.drawPath(waveStrokeLowerA, waveGlowPaint)

            waveSecondaryStrokePaint.alpha = (176f * reveal).toInt().coerceIn(0, 255)
            canvas.drawPath(waveStrokeUpperB, waveSecondaryStrokePaint)
            canvas.drawPath(waveStrokeLowerB, waveSecondaryStrokePaint)

            wavePrimaryStrokePaint.alpha = (242f * reveal).toInt().coerceIn(0, 255)
            canvas.drawPath(waveStrokeUpperA, wavePrimaryStrokePaint)
            canvas.drawPath(waveStrokeLowerA, wavePrimaryStrokePaint)
        }

        private fun buildSmoothMirroredPaths(
            upperY: FloatArray,
            lowerY: FloatArray,
            fillOut: Path,
            upperStrokeOut: Path,
            lowerStrokeOut: Path
        ) {
            val n = waveSampleCount
            fillOut.reset()
            upperStrokeOut.reset()
            lowerStrokeOut.reset()

            fillOut.moveTo(waveX[0], upperY[0])
            upperStrokeOut.moveTo(waveX[0], upperY[0])
            lowerStrokeOut.moveTo(waveX[0], lowerY[0])

            for (i in 0 until n - 1) {
                val x0 = waveX[i]
                val x1 = waveX[i + 1]
                val midX = (x0 + x1) * 0.5f
                fillOut.cubicTo(midX, upperY[i], midX, upperY[i + 1], x1, upperY[i + 1])
                upperStrokeOut.cubicTo(midX, upperY[i], midX, upperY[i + 1], x1, upperY[i + 1])
                lowerStrokeOut.cubicTo(midX, lowerY[i], midX, lowerY[i + 1], x1, lowerY[i + 1])
            }

            // Close mirrored bottom contour smoothly back to left tip
            for (i in n - 1 downTo 1) {
                val x0 = waveX[i]
                val x1 = waveX[i - 1]
                val midX = (x0 + x1) * 0.5f
                fillOut.cubicTo(midX, lowerY[i], midX, lowerY[i - 1], x1, lowerY[i - 1])
            }
            fillOut.close()
        }

        private fun norm(t: Float, startMs: Float, endMs: Float): Float {
            if (endMs <= startMs) return 1f
            return ((t - startMs) / (endMs - startMs)).coerceIn(0f, 1f)
        }

        private fun easeOutCubic(x: Float): Float {
            val inv = 1f - x
            return 1f - inv * inv * inv
        }

        private fun easeOutBack(x: Float): Float {
            val c1 = 1.45f
            val c3 = c1 + 1f
            val xm1 = x - 1f
            return 1f + c3 * xm1 * xm1 * xm1 + c1 * xm1 * xm1
        }
    }

    companion object {
        private const val INTRO_TOTAL_MS = 1850f
        private const val MINOR_TICK_COUNT = 168
        private const val MAJOR_TICK_COUNT = 12
        private const val WAVE_SAMPLES = 46
        private const val WORDMARK = "TIGERBEATS"
        private const val SUBTITLE = "MGarmac-o EDITION"
    }
}
