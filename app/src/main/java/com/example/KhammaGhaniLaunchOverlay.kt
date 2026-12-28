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
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Full-bleed Game Booster-style cinematic action opening overlay featuring:
 * - Theme-matched dynamic energy backdrop, diagonal booster slashes, and rotating turbo rings
 * - Realistic brushed 24k royal gold Rajputana mustache blended seamlessly with PorterDuff SCREEN
 * - Bundled calligraphy rendering for Hindi ("खम्मा घणी") and English ("Khamma Ghani") in royal gold
 * - Safe WindowInsets padding on inner content so it never overlaps status bars, cutouts, or nav bars
 *   on either legacy Android (API 24–34) or enforced edge-to-edge Android (API 35–36+).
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

@SuppressLint("ViewConstructor")
class KhammaGhaniLaunchOverlay(
    context: Context,
    private val themeSpec: LiquidThemePalette.Spec,
    private val onSkipRequested: () -> Unit,
    private val onRetryRequested: (() -> Unit)? = null
) : FrameLayout(context) {

    private val isRoyalGold: Boolean = themeSpec.id == "gold"
    private val primaryRimColor: Int = if (isRoyalGold) GOLD_MID else themeSpec.accentColor
    private val brightTextColor: Int = if (isRoyalGold) Color.parseColor("#FFF0BE") else themeSpec.badgeTextColor
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stageView: BoosterStageView
    private var mustacheView: RoyalMustacheView? = null
    private var metallicCrestView: MetallicCrestView? = null
    private val innerContent: LinearLayout
    private val statusLabel: TextView
    private val percentLabel: TextView
    private val waveformSheetView: AcousticWaveformSheetView
    private val recoveryRow: LinearLayout
    private val reloadBtn: TextView
    private val openNowBtn: TextView
    private var currentProgress: Float = 0.04f
    private var progressAnimator: ValueAnimator? = null
    private var ambientAnimator: ValueAnimator? = null
    private var released = false
    private var allowTapSkip = false
    private var errorShown = false

    private val allowSkipRunnable = Runnable { allowTapSkip = true }
    private val slowLoadRecoveryRunnable = Runnable {
        if (!released && !errorShown && currentProgress < 0.99f) {
            statusLabel.text = "Taking longer than usual — you can reload or enter now"
            statusLabel.setTextColor(Color.parseColor("#FDE68A"))
            showRecoveryControls()
        }
    }

    init {
        isClickable = true
        isFocusable = true
        setBackgroundColor(computeDeepStageColor(themeSpec))

        // Full-bleed edge-to-edge backdrop canvas (no system bar gap on API 24–36)
        stageView = BoosterStageView(context, themeSpec).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(stageView)

        // Safe inner container receives system bar + cutout insets so nothing ever overlaps
        innerContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setPadding(dp(22), dp(24), dp(22), dp(22))
        }

        val hindiTypeface = loadFontSafe(R.font.rozha_one, Typeface.SERIF)
        val scriptTypeface = loadFontSafe(R.font.great_vibes, Typeface.create(Typeface.SERIF, Typeface.ITALIC))
        val editorialTypeface = loadFontSafe(R.font.bebas_neue, Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
        val displayTypeface = loadFontSafe(R.font.space_grotesk, Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
        val monoTypeface = loadFontSafe(R.font.jetbrains_mono, Typeface.MONOSPACE)

        // Top row: compact Game Booster badge + accessible 48dp SKIP control
        val topRow = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val boostPill = TextView(context).apply {
            text = if (isRoyalGold) "MGarmac-o TURBO" else themeSpec.displayLabel.uppercase()
            typeface = monoTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.16f
            setTextColor(brightTextColor)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(ColorUtils.setAlphaComponent(themeSpec.accentColor, 52))
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryRimColor, 175))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL)
        }

        val skipBtn = TextView(context).apply {
            text = "SKIP ›"
            typeface = displayTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.14f
            gravity = Gravity.CENTER
            contentDescription = "Skip launch intro"
            minimumHeight = dp(48)
            minimumWidth = dp(72)
            setPadding(dp(14), 0, dp(14), 0)
            setTextColor(if (isRoyalGold) Color.parseColor("#F8E7B9") else Color.parseColor("#F3F6FB"))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(Color.argb(110, 12, 14, 20))
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryRimColor, 145))
            }
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(48), Gravity.END or Gravity.CENTER_VERTICAL)
            setOnClickListener { triggerSkip() }
        }
        topRow.addView(boostPill)
        topRow.addView(skipBtn)
        innerContent.addView(topRow)

        // Top flexible spacer
        innerContent.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        })

        // Brand kicker
        val kicker = TextView(context).apply {
            text = "TIGERBEATS STUDIO · MG EDITION"
            typeface = displayTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            letterSpacing = 0.24f
            gravity = Gravity.CENTER
            setTextColor(if (isRoyalGold) Color.parseColor("#F5DF9D") else brightTextColor)
            alpha = 0f
            translationY = dp(-12).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        innerContent.addView(kicker)

        val animatedHeroes = mutableListOf<View>()
        if (isRoyalGold) {
            // Realistic 24k Royal Gold Mustache hero emblem (Exclusive to Royal Gold)
            val mView = RoyalMustacheView(context, themeSpec).apply {
                alpha = 0f
                scaleX = 0.72f
                scaleY = 0.72f
                contentDescription = "Royal gold mustache emblem"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(168)
                ).apply {
                    topMargin = dp(2)
                    bottomMargin = dp(4)
                }
            }
            mustacheView = mView
            innerContent.addView(mView)

            // Royal ornamental gold divider with center diamond
            val divider = RoyalDividerView(context, GOLD_MID, GOLD_BRIGHT).apply {
                alpha = 0f
                scaleX = 0.2f
                layoutParams = LinearLayout.LayoutParams(dp(236), dp(20)).apply {
                    bottomMargin = dp(8)
                }
            }
            innerContent.addView(divider)

            // Hindi Calligraphy: खम्मा घणी (Exclusive to Royal Gold)
            val hindiGreeting = GoldCalligraphyTextView(
                context = context,
                label = "खम्मा घणी",
                fontFace = hindiTypeface,
                textSp = 44f,
                letterGap = 0.03f,
                gradientColors = intArrayOf(
                    Color.parseColor("#FFF9DF"),
                    Color.parseColor("#FFD86B"),
                    Color.parseColor("#D9931B"),
                    Color.parseColor("#FFE89A")
                ),
                glowColor = Color.parseColor("#B46B08")
            ).apply {
                alpha = 0f
                translationY = dp(18).toFloat()
                scaleX = 0.90f
                scaleY = 0.90f
                contentDescription = "खम्मा घणी"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(2)
                    bottomMargin = dp(2)
                }
            }
            innerContent.addView(hindiGreeting)

            // English Calligraphy: Khamma Ghani (Exclusive to Royal Gold)
            val engGreeting = GoldCalligraphyTextView(
                context = context,
                label = "Khamma Ghani",
                fontFace = scriptTypeface,
                textSp = 38f,
                letterGap = 0.02f,
                gradientColors = intArrayOf(
                    Color.parseColor("#FFFDF5"),
                    Color.parseColor("#FBE3A1"),
                    Color.parseColor("#E1AE41"),
                    Color.parseColor("#FFF0C2")
                ),
                glowColor = themeSpec.accentColor
            ).apply {
                alpha = 0f
                translationY = dp(14).toFloat()
                contentDescription = "Khamma Ghani"
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(10)
                }
            }
            innerContent.addView(engGreeting)

            val tagline = TextView(context).apply {
                text = "ROYAL SOUND · FEEL EVERY BEAT"
                typeface = monoTypeface
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                letterSpacing = 0.22f
                gravity = Gravity.CENTER
                setTextColor(ColorUtils.setAlphaComponent(Color.parseColor("#F3E1B2"), 205))
                alpha = 0f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            innerContent.addView(tagline)
            animatedHeroes.addAll(listOf(mView, divider, hindiGreeting, engGreeting, tagline))
        } else {
            // Sculpted 3D metallic MG Tiger crest (full clarity, floating with no flat 2D border)
            val crestSizeDp = (min(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / resources.displayMetrics.density * 0.56f)
                .toInt()
                .coerceIn(176, 232)
            val crestView = MetallicCrestView(context, themeSpec).apply {
                alpha = 0f
                scaleX = 0.78f
                scaleY = 0.78f
                contentDescription = "TigerBeats MG 3D Metallic Logo"
                layoutParams = LinearLayout.LayoutParams(dp(crestSizeDp), dp(crestSizeDp)).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(10)
                }
            }
            metallicCrestView = crestView
            innerContent.addView(crestView)

            val divider = RoyalDividerView(context, themeSpec.accentColor, themeSpec.secondaryAccentColor).apply {
                alpha = 0f
                scaleX = 0.2f
                layoutParams = LinearLayout.LayoutParams(dp(220), dp(18)).apply {
                    bottomMargin = dp(14)
                }
            }
            innerContent.addView(divider)

            val headline = TextView(context).apply {
                text = "TIGERBEATS STUDIO"
                typeface = displayTypeface
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
                letterSpacing = 0.16f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setShadowLayer(18f, 0f, 6f, ColorUtils.setAlphaComponent(Color.BLACK, 200))
                alpha = 0f
                translationY = dp(16).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
            }
            innerContent.addView(headline)

            val editionTitle = TextView(context).apply {
                text = themeSpec.displayLabel.uppercase()
                typeface = monoTypeface
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                letterSpacing = 0.24f
                gravity = Gravity.CENTER
                setTextColor(themeSpec.accentColor)
                setShadowLayer(14f, 0f, 2f, ColorUtils.setAlphaComponent(themeSpec.accentColor, 150))
                alpha = 0f
                translationY = dp(12).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            innerContent.addView(editionTitle)

            val tagline = TextView(context).apply {
                text = "MGarmac-o · 32-BIT SPATIAL AUDIO"
                typeface = monoTypeface
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                letterSpacing = 0.20f
                gravity = Gravity.CENTER
                setTextColor(ColorUtils.setAlphaComponent(Color.parseColor("#F1F5F9"), 215))
                alpha = 0f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            innerContent.addView(tagline)
            animatedHeroes.addAll(listOf(crestView, divider, headline, editionTitle, tagline))
        }

        // Bottom flexible spacer
        innerContent.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1.05f)
        })

        // Game Booster bottom telemetry module
        val telemetryBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0f
            translationY = dp(14).toFloat()
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.argb(158, 10, 11, 16))
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryRimColor, 120))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        statusLabel = TextView(context).apply {
            text = "Starting TigerBeats Studio…"
            typeface = monoTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            letterSpacing = 0.08f
            setTextColor(if (isRoyalGold) Color.parseColor("#F8E8BA") else Color.parseColor("#E2E8F0"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        percentLabel = TextView(context).apply {
            text = "4%"
            typeface = displayTypeface
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(if (isRoyalGold) GOLD_BRIGHT else themeSpec.secondaryAccentColor)
        }
        statusRow.addView(statusLabel)
        statusRow.addView(percentLabel)

        waveformSheetView = AcousticWaveformSheetView(
            context = context,
            accentColor = if (isRoyalGold) GOLD_MID else themeSpec.accentColor,
            secondaryColor = if (isRoyalGold) GOLD_BRIGHT else themeSpec.secondaryAccentColor,
            highlightColor = if (isRoyalGold) Color.parseColor("#FFFDF0") else Color.WHITE
        ).apply {
            contentDescription = "Audio waveform loading sheet"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(68)
            )
        }

        // Real recovery bar shown automatically if loading stalls (>5s) or hits a WebView error
        recoveryRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            alpha = 0f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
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
                setColor(primaryRimColor)
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(8) }
            setOnClickListener {
                errorShown = false
                hideRecoveryControls()
                statusLabel.text = "Reloading Studio…"
                statusLabel.setTextColor(if (isRoyalGold) Color.parseColor("#F8E8BA") else Color.parseColor("#E2E8F0"))
                setProgressImmediate(0.10f)
                onRetryRequested?.invoke()
                mainHandler.removeCallbacks(slowLoadRecoveryRunnable)
                mainHandler.postDelayed(slowLoadRecoveryRunnable, 5500L)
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
                setColor(Color.argb(150, 20, 24, 34))
                setStroke(dp(1), ColorUtils.setAlphaComponent(primaryRimColor, 155))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener { triggerSkip() }
        }
        recoveryRow.addView(reloadBtn)
        recoveryRow.addView(openNowBtn)

        telemetryBox.addView(statusRow)
        telemetryBox.addView(waveformSheetView)
        telemetryBox.addView(recoveryRow)
        innerContent.addView(telemetryBox)

        addView(innerContent)

        // Apply safe insets only to innerContent so full-bleed stage fills behind bars on API 24–36
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            innerContent.setPadding(
                safe.left + dp(20),
                safe.top + dp(14),
                safe.right + dp(20),
                safe.bottom + dp(18)
            )
            insets
        }
        setOnClickListener {
            if (allowTapSkip) triggerSkip()
        }

        // Load photorealistic hero backdrop for non-Gold themes + crisp 3D metallic crest, or mustache for Royal Gold
        if (isRoyalGold) {
            decodeMustacheBitmapAsync()
        } else {
            decodeMetallicCrestAsync()
            decodeHeroBackdropAsync()
        }

        // Staggered Game Booster action entrance choreography
        kicker.animate().alpha(1f).translationY(0f).setStartDelay(80L).setDuration(360L)
            .setInterpolator(DecelerateInterpolator()).start()
        animatedHeroes[0].animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(60L).setDuration(560L)
            .setInterpolator(OvershootInterpolator(1.35f)).start()
        animatedHeroes[1].animate().alpha(1f).scaleX(1f).setStartDelay(240L).setDuration(420L)
            .setInterpolator(DecelerateInterpolator()).start()
        animatedHeroes[2].animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setStartDelay(300L).setDuration(500L)
            .setInterpolator(OvershootInterpolator(1.08f)).start()
        animatedHeroes[3].animate().alpha(1f).translationY(0f).setStartDelay(440L).setDuration(480L)
            .setInterpolator(DecelerateInterpolator()).start()
        animatedHeroes[4].animate().alpha(1f).setStartDelay(580L).setDuration(380L).start()
        telemetryBox.animate().alpha(1f).translationY(0f).setStartDelay(160L).setDuration(380L)
            .setInterpolator(DecelerateInterpolator()).start()

        startAnimations()
        setProgressImmediate(0.04f)
        mainHandler.postDelayed(allowSkipRunnable, 220L)
        mainHandler.postDelayed(slowLoadRecoveryRunnable, 5500L)
    }

    private fun startAnimations() {
        ambientAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val v = anim.animatedValue as Float
                stageView.phase = v
                mustacheView?.shimmerPhase = v
                metallicCrestView?.shimmerPhase = v
                waveformSheetView.phase = v
            }
            start()
        }
    }

    /** Updates the loading progress bar and stage label from REAL Chromium/Studio boot milestones. */
    fun updateLoadProgress(percent: Int, stageText: String) {
        if (released) return
        val clamped = percent.coerceIn(0, 100) / 100f
        if (!errorShown) {
            statusLabel.text = stageText
            statusLabel.setTextColor(if (isRoyalGold) Color.parseColor("#F8E8BA") else Color.parseColor("#E2E8F0"))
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
        waveformSheetView.progress = currentProgress
        stageView.bootProgress = currentProgress
        percentLabel.text = "${(currentProgress * 100f).toInt().coerceIn(0, 100)}%"
    }

    private fun showRecoveryControls() {
        if (recoveryRow.visibility == View.VISIBLE) return
        recoveryRow.visibility = View.VISIBLE
        recoveryRow.animate().alpha(1f).setDuration(200L).start()
    }

    private fun hideRecoveryControls() {
        recoveryRow.animate().cancel()
        recoveryRow.alpha = 0f
        recoveryRow.visibility = View.GONE
    }

    private fun decodeMustacheBitmapAsync() {
        Thread {
            val bmp = try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                BitmapFactory.decodeResource(resources, R.drawable.img_royal_gold_mustache_1797678776702, opts)
            } catch (_: Throwable) {
                null
            }
            if (bmp != null) {
                mainHandler.post {
                    val mv = mustacheView
                    if (!released && mv != null) {
                        mv.setMustacheBitmap(bmp)
                    } else {
                        runCatching { bmp.recycle() }
                    }
                }
            }
        }.apply { isDaemon = true }.start()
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
                    val cv = metallicCrestView
                    if (!released && cv != null) {
                        cv.setCrestBitmap(bmp)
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
            "violet" -> R.drawable.img_bg_aurora_waterfall_uhd_1797128054177
            "light" -> R.drawable.creamy_pink_mix_1797838836859
            else -> 0
        }
        if (resId == 0) return
        Thread {
            val bmp = try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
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
        ambientAnimator?.cancel()
        ambientAnimator = null
        animate().cancel()
        recoveryRow.animate().cancel()
        innerContent.animate().cancel()
        for (i in 0 until innerContent.childCount) {
            innerContent.getChildAt(i)?.animate()?.cancel()
        }
        mustacheView?.releaseBitmap()
        metallicCrestView?.releaseBitmap()
        stageView.releaseBackdropBitmap()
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
        // Keep the opening action scene richly dark so royal 24k gold gleams in every theme
        return if (spec.isLightSystemBars) Color.parseColor("#180A12") else spec.windowBgColor
    }

    /**
     * Full-bleed Game Booster arena backdrop: radial power glow, diagonal speed slashes,
     * counter-rotating turbo telemetry arcs, shockwave pulse, and rising golden embers.
     */
    private class BoosterStageView(
        context: Context,
        private val spec: LiquidThemePalette.Spec
    ) : View(context) {

        var phase: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        var bootProgress: Float = 0f

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = 185
        }
        private val backdropRect = RectF()
        private var backdropBmp: Bitmap? = null
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val slashPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arcRect = RectF()
        private val isGold = spec.id == "gold"
        private val primaryGlow = if (isGold) GOLD_MID else spec.accentColor
        private val brightGlow = if (isGold) GOLD_BRIGHT else spec.secondaryAccentColor
        private val accentColor = if (spec.isLightSystemBars) Color.parseColor("#F43F85") else spec.accentColor
        private val deepBg = if (spec.isLightSystemBars) Color.parseColor("#11172B") else spec.windowBgColor
        private val midBg = if (spec.isLightSystemBars) Color.parseColor("#1E2846") else ColorUtils.blendARGB(spec.surfaceStartColor, Color.BLACK, 0.25f)

        private val embers = Array(32) { i ->
            val rng = Random(i * 97 + 13)
            floatArrayOf(
                rng.nextFloat(),                  // x norm
                rng.nextFloat(),                  // y start norm
                0.18f + rng.nextFloat() * 0.42f,  // speed
                1.4f + rng.nextFloat() * 2.8f,    // radius dp
                rng.nextFloat()                   // gold vs accent tint
            )
        }

        private var slashGoldShader: LinearGradient? = null
        private var slashAccentShader: LinearGradient? = null
        private val slashMatrix = Matrix()
        private var glowShader: RadialGradient? = null
        private val glowMatrix = Matrix()
        private var halfBandPx: Float = 0f

        fun setBackdropBitmap(bmp: Bitmap) {
            backdropBmp = bmp
            invalidate()
        }

        fun releaseBackdropBitmap() {
            val old = backdropBmp
            backdropBmp = null
            if (old != null && !old.isRecycled) runCatching { old.recycle() }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val wf = w.toFloat()
            val hf = h.toFloat()
            val density = resources.displayMetrics.density
            val minDim = min(wf, hf)
            halfBandPx = 34f * density
            bgPaint.shader = LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(deepBg, midBg, Color.parseColor("#0A0A0D")),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            vignettePaint.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    ColorUtils.setAlphaComponent(deepBg, 155),
                    ColorUtils.setAlphaComponent(deepBg, 72),
                    ColorUtils.setAlphaComponent(deepBg, 148),
                    Color.parseColor("#0D0D0D")
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            slashGoldShader = LinearGradient(
                0f, -halfBandPx, 0f, halfBandPx,
                intArrayOf(Color.TRANSPARENT, primaryGlow, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            slashAccentShader = LinearGradient(
                0f, -halfBandPx, 0f, halfBandPx,
                intArrayOf(Color.TRANSPARENT, accentColor, Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            glowShader = RadialGradient(
                0f, 0f, (minDim * 0.58f).coerceAtLeast(1f),
                intArrayOf(
                    ColorUtils.setAlphaComponent(primaryGlow, 90),
                    ColorUtils.setAlphaComponent(accentColor, 44),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cy = h * 0.40f
            val density = resources.displayMetrics.density
            val minDim = min(w, h)

            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val bmp = backdropBmp
            if (bmp != null && !bmp.isRecycled) {
                val bmpRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
                val viewRatio = w / h
                val dstW: Float
                val dstH: Float
                if (bmpRatio > viewRatio) {
                    dstH = h
                    dstW = h * bmpRatio
                } else {
                    dstW = w
                    dstH = w / bmpRatio
                }
                val left = (w - dstW) * 0.5f
                val top = (h - dstH) * 0.25f
                backdropRect.set(left, top, left + dstW, top + dstH)
                canvas.drawBitmap(bmp, null, backdropRect, backdropPaint)
                canvas.drawRect(0f, 0f, w, h, vignettePaint)
            }

            // Diagonal Game Booster speed slashes sweeping across the arena
            val slashShift = (bootProgress * 0.55f + phase * 0.25f) % 1f
            canvas.save()
            canvas.rotate(-22f, cx, cy)
            for (i in 0 until 3) {
                val bandY = ((slashShift + i * 0.34f) % 1f) * (h * 1.4f) - h * 0.2f
                val alpha = (28 + (1f - kotlin.math.abs(i - 1) * 0.45f) * 32).toInt().coerceIn(10, 62)
                val activeShader = if (i % 2 == 0) slashGoldShader else slashAccentShader
                if (activeShader != null) {
                    slashMatrix.setTranslate(0f, bandY)
                    activeShader.setLocalMatrix(slashMatrix)
                    slashPaint.shader = activeShader
                    slashPaint.alpha = alpha
                    canvas.drawRect(-w * 0.5f, bandY - halfBandPx, w * 1.5f, bandY + halfBandPx, slashPaint)
                }
            }
            slashPaint.alpha = 255
            canvas.restore()

            // Central aura behind emblem
            val pulse = 0.90f + 0.14f * sin(phase * 2.0 * PI).toFloat()
            glowShader?.let { shader ->
                glowMatrix.setScale(pulse, pulse)
                glowMatrix.postTranslate(cx, cy)
                shader.setLocalMatrix(glowMatrix)
                glowPaint.shader = shader
                canvas.drawCircle(cx, cy, minDim * 0.58f * pulse, glowPaint)
            }

            // Expanding Game Booster shockwave pulse
            val shockProg = (bootProgress * 1.6f).coerceAtMost(1f)
            if (shockProg > 0.02f && shockProg < 0.98f) {
                val shockR = minDim * (0.12f + 0.52f * shockProg)
                ringPaint.strokeWidth = (3.5f * (1f - shockProg) + 0.8f) * density
                ringPaint.color = ColorUtils.setAlphaComponent(brightGlow, ((1f - shockProg) * 165).toInt())
                canvas.drawCircle(cx, cy, shockR, ringPaint)
            }

            // Counter-rotating turbo arc rings
            val outerR = minDim * 0.42f
            val innerR = minDim * 0.34f
            arcRect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
            ringPaint.strokeWidth = 2.0f * density
            ringPaint.color = ColorUtils.setAlphaComponent(primaryGlow, 125)
            val rotA = phase * 360f
            for (s in 0 until 4) {
                canvas.drawArc(arcRect, rotA + s * 90f, 44f, false, ringPaint)
            }

            arcRect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            ringPaint.strokeWidth = 1.4f * density
            ringPaint.color = ColorUtils.setAlphaComponent(accentColor, 145)
            val rotB = -phase * 360f * 1.35f
            for (s in 0 until 6) {
                canvas.drawArc(arcRect, rotB + s * 60f, 24f, false, ringPaint)
            }

            // Subtle corner HUD brackets for Game Booster framing
            val br = 22f * density
            val pad = 16f * density
            ringPaint.strokeWidth = 1.6f * density
            ringPaint.color = ColorUtils.setAlphaComponent(brightGlow, 95)
            canvas.drawLine(pad, pad + br, pad, pad, ringPaint)
            canvas.drawLine(pad, pad, pad + br, pad, ringPaint)
            canvas.drawLine(w - pad - br, pad, w - pad, pad, ringPaint)
            canvas.drawLine(w - pad, pad, w - pad, pad + br, ringPaint)
            canvas.drawLine(pad, h - pad - br, pad, h - pad, ringPaint)
            canvas.drawLine(pad, h - pad, pad + br, h - pad, ringPaint)
            canvas.drawLine(w - pad - br, h - pad, w - pad, h - pad, ringPaint)
            canvas.drawLine(w - pad, h - pad - br, w - pad, h - pad, ringPaint)

            // Floating theme-matched ember dust
            for (e in embers) {
                val ex = (e[0] + 0.025f * sin((phase * 2.0 * PI + e[1] * 8.0)).toFloat()) * w
                val ey = ((e[1] - phase * e[2] + 10f) % 1f) * h
                val twinkle = 0.45f + 0.55f * sin((phase * 4.0 * PI + e[0] * 12.0)).toFloat()
                sparkPaint.color = if (e[4] > 0.3f) {
                    ColorUtils.setAlphaComponent(brightGlow, (140 * twinkle).toInt().coerceIn(25, 220))
                } else {
                    ColorUtils.setAlphaComponent(accentColor, (125 * twinkle).toInt().coerceIn(25, 190))
                }
                canvas.drawCircle(ex, ey, e[3] * density * (0.7f + 0.3f * twinkle), sparkPaint)
            }
        }
    }

    /**
     * Renders the photorealistic 24k royal gold mustache image using SCREEN blend mode
     * so its pure black backdrop melts completely into the glowing energy stage,
     * topped with a smooth sweeping metallic specular glint.
     */
    private class RoyalMustacheView(
        context: Context,
        private val spec: LiquidThemePalette.Spec
    ) : View(context) {

        private var mustacheBmp: Bitmap? = null
        private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        }
        private val drawRect = RectF()
        private val fallbackPath = Path()
        private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val drawMatrix = Matrix()
        private var sheenShader: LinearGradient? = null

        var shimmerPhase: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        init {
            // Enable isolated layer so PorterDuff SCREEN & SRC_ATOP blend cleanly
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val wf = w.toFloat()
            val hf = h.toFloat()
            sheenShader = LinearGradient(
                -wf * 0.14f, 0f, wf * 0.14f, hf * 0.4f,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(68, 255, 248, 212),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            sheenPaint.shader = sheenShader
            val cx = wf * 0.5f
            val cy = hf * 0.56f
            val s = min(wf / 260f, hf / 110f)
            fallbackPaint.shader = LinearGradient(
                cx - 115f * s, cy, cx + 115f * s, cy,
                intArrayOf(GOLD_DEEP, GOLD_BRIGHT, GOLD_MID, GOLD_BRIGHT, GOLD_DEEP),
                floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                Shader.TileMode.CLAMP
            )
            fallbackPaint.setShadowLayer(12f, 0f, 4f, ColorUtils.setAlphaComponent(spec.accentColor, 140))
        }

        fun setMustacheBitmap(bmp: Bitmap) {
            mustacheBmp = bmp
            invalidate()
        }

        fun releaseBitmap() {
            val old = mustacheBmp
            mustacheBmp = null
            if (old != null && !old.isRecycled) runCatching { old.recycle() }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val bmp = mustacheBmp
            if (bmp != null && !bmp.isRecycled) {
                val bmpRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
                val viewRatio = w / h
                val dstW: Float
                val dstH: Float
                if (bmpRatio > viewRatio) {
                    dstW = w * 1.02f
                    dstH = dstW / bmpRatio
                } else {
                    dstH = h * 1.08f
                    dstW = dstH * bmpRatio
                }
                val left = (w - dstW) * 0.5f
                val top = (h - dstH) * 0.5f
                drawRect.set(left, top, left + dstW, top + dstH)
                val save = canvas.saveLayer(0f, 0f, w, h, null)
                canvas.drawBitmap(bmp, null, drawRect, screenPaint)

                // Soft moving metallic specular glint across the sculpted gold
                val sheenX = ((shimmerPhase * 1.45f) % 1.45f - 0.22f) * w
                sheenShader?.let { shader ->
                    drawMatrix.setTranslate(sheenX, 0f)
                    shader.setLocalMatrix(drawMatrix)
                    canvas.drawRect(drawRect, sheenPaint)
                }
                canvas.restoreToCount(save)
                // Keep subtle tint glow synced with active theme behind tips
                imgPaint.alpha = 255
                drawMatrix.reset()
            } else {
                // Crisp royal gold vector placeholder for the brief millisecond before bitmap decode finishes
                val cx = w * 0.5f
                val cy = h * 0.56f
                val s = min(w / 260f, h / 110f)
                fallbackPath.reset()
                fallbackPath.moveTo(cx, cy - 8f * s)
                fallbackPath.cubicTo(cx - 24f * s, cy - 30f * s, cx - 72f * s, cy - 26f * s, cx - 102f * s, cy + 4f * s)
                fallbackPath.cubicTo(cx - 118f * s, cy + 16f * s, cx - 122f * s, cy - 8f * s, cx - 108f * s, cy - 16f * s)
                fallbackPath.cubicTo(cx - 98f * s, cy - 12f * s, cx - 104f * s, cy + 2f * s, cx - 96f * s, cy + 2f * s)
                fallbackPath.cubicTo(cx - 66f * s, cy - 6f * s, cx - 30f * s, cy - 2f * s, cx, cy + 12f * s)
                fallbackPath.cubicTo(cx + 30f * s, cy - 2f * s, cx + 66f * s, cy - 6f * s, cx + 96f * s, cy + 2f * s)
                fallbackPath.cubicTo(cx + 104f * s, cy + 2f * s, cx + 98f * s, cy - 12f * s, cx + 108f * s, cy - 16f * s)
                fallbackPath.cubicTo(cx + 122f * s, cy - 8f * s, cx + 118f * s, cy + 16f * s, cx + 102f * s, cy + 4f * s)
                fallbackPath.cubicTo(cx + 72f * s, cy - 26f * s, cx + 24f * s, cy - 30f * s, cx, cy - 8f * s)
                fallbackPath.close()
                canvas.drawPath(fallbackPath, fallbackPaint)
            }
        }
    }

    /** Ornamental filigree line with center diamond tinted to the active theme */
    private class RoyalDividerView(
        context: Context,
        private val outerColor: Int,
        private val centerColor: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val diamond = Path()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val cy = h * 0.5f
            paint.shader = LinearGradient(
                0f, cy, w.toFloat(), cy,
                intArrayOf(Color.TRANSPARENT, outerColor, centerColor, outerColor, Color.TRANSPARENT),
                floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cy = h * 0.5f
            val cx = w * 0.5f
            val d = resources.displayMetrics.density
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f * d
            canvas.drawLine(0f, cy, cx - 10f * d, cy, paint)
            canvas.drawLine(cx + 10f * d, cy, w, cy, paint)

            paint.style = Paint.Style.FILL
            diamond.reset()
            diamond.moveTo(cx, cy - 5.5f * d)
            diamond.lineTo(cx + 5.5f * d, cy)
            diamond.lineTo(cx, cy + 5.5f * d)
            diamond.lineTo(cx - 5.5f * d, cy)
            diamond.close()
            canvas.drawPath(diamond, paint)
        }
    }

    /**
     * Renders Devanagari or Latin calligraphy with a rich multi-stop royal gold LinearGradient shader,
     * warm ambient outer glow, and crisp antialiasing so matras/ligatures render flawlessly.
     */
    private class GoldCalligraphyTextView(
        context: Context,
        private val label: String,
        fontFace: Typeface,
        textSp: Float,
        letterGap: Float,
        private val gradientColors: IntArray,
        private val glowColor: Int
    ) : View(context) {

        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = fontFace
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSp, resources.displayMetrics)
            textAlign = Paint.Align.CENTER
            letterSpacing = letterGap
        }
        private val glowPaint = TextPaint(textPaint)

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            glowPaint.color = ColorUtils.setAlphaComponent(glowColor, 185)
            glowPaint.setShadowLayer(18f, 0f, 3f, ColorUtils.setAlphaComponent(glowColor, 200))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val fm = textPaint.fontMetrics
            val padY = (14f * resources.displayMetrics.density).toInt()
            val desiredH = (fm.descent - fm.ascent).toInt() + padY * 2
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, desiredH)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val fm = textPaint.fontMetrics
            val baselineY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f
            val textW = textPaint.measureText(label).coerceAtLeast(100f)
            val left = (w.toFloat() - textW) * 0.5f
            textPaint.shader = LinearGradient(
                left, baselineY + fm.ascent,
                left + textW, baselineY + fm.descent,
                gradientColors,
                null,
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val fm = textPaint.fontMetrics
            val baselineY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f
            // Soft outer halo first, then sharp metallic gold glyph fill
            canvas.drawText(label, w * 0.5f, baselineY, glowPaint)
            canvas.drawText(label, w * 0.5f, baselineY, textPaint)
        }
    }

    /**
     * Renders the sculpted 3D machined titanium & chrome MG Tiger crest at full clarity,
     * floating directly over a soft ambient theme glow with a smooth hardware-accelerated
     * diagonal metallic specular sheen clipped cleanly to the crest silhouette.
     */
    private class MetallicCrestView(
        context: Context,
        private val spec: LiquidThemePalette.Spec
    ) : View(context) {

        private var crestBmp: Bitmap? = null
        private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        }
        private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val drawRect = RectF()
        private val drawMatrix = Matrix()
        private var sheenShader: LinearGradient? = null

        var shimmerPhase: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        init {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val wf = w.toFloat()
            val hf = h.toFloat()
            auraPaint.shader = RadialGradient(
                wf * 0.5f, hf * 0.50f, min(wf, hf) * 0.48f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(spec.accentColor, 95),
                    ColorUtils.setAlphaComponent(spec.secondaryAccentColor, 34),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            sheenShader = LinearGradient(
                -wf * 0.16f, 0f, wf * 0.16f, hf * 0.36f,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(105, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            sheenPaint.shader = sheenShader
        }

        fun setCrestBitmap(bmp: Bitmap) {
            crestBmp = bmp
            invalidate()
        }

        fun releaseBitmap() {
            val old = crestBmp
            crestBmp = null
            if (old != null && !old.isRecycled) runCatching { old.recycle() }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val cx = w * 0.5f
            val cy = h * 0.5f
            val pulse = 0.92f + 0.08f * sin(shimmerPhase * 2.0 * PI).toFloat()
            canvas.drawCircle(cx, cy, min(w, h) * 0.48f * pulse, auraPaint)

            val bmp = crestBmp ?: return
            if (bmp.isRecycled) return

            val floatOffset = sin(shimmerPhase * 2.0 * PI).toFloat() * (3.0f * resources.displayMetrics.density)
            val pad = min(w, h) * 0.02f
            drawRect.set(pad, pad + floatOffset, w - pad, h - pad + floatOffset)

            val save = canvas.saveLayer(0f, 0f, w, h, null)
            canvas.drawBitmap(bmp, null, drawRect, imgPaint)

            val sheenX = ((shimmerPhase * 1.45f) % 1.45f - 0.22f) * w
            sheenShader?.let { shader ->
                drawMatrix.setTranslate(sheenX, 0f)
                shader.setLocalMatrix(drawMatrix)
                canvas.drawRect(drawRect, sheenPaint)
            }
            canvas.restoreToCount(save)
        }
    }

    /**
     * Glassmorphic Acoustic Waveform Sheet: translucent beveled rounded card containing
     * a crisp center axis, studio grid ticks, dual layered silk harmonic wave ribbons,
     * 36 mirror-symmetrical audio bars with live wave animation, and a luminous playhead
     * sweeping seamlessly from 0% to 100% with boot progress.
     */
    private class AcousticWaveformSheetView(
        context: Context,
        private val accentColor: Int,
        private val secondaryColor: Int,
        private val highlightColor: Int
    ) : View(context) {

        var progress: Float = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        var phase: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        private val barCount = 36
        private val barEnvelope = FloatArray(barCount) { i ->
            val norm = i.toFloat() / (barCount - 1).coerceAtLeast(1)
            val arch = sin(norm * PI).toFloat().let { it * it * 0.65f + it * 0.35f }
            val harmonic = 0.56f + 0.44f * kotlin.math.abs(sin(norm * PI * 4.5 + 0.4)).toFloat()
            (0.18f + arch * harmonic * 0.82f).coerceIn(0.16f, 0.96f)
        }

        private val sheetBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheetRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val topHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val barActivePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barIdlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val headLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val headGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        private val sheetRect = RectF()
        private val barRect = RectF()
        private val clipPath = Path()
        private val wavePathA = Path()
        private val wavePathB = Path()
        private var headGlowShader: RadialGradient? = null
        private val headGlowMatrix = Matrix()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w <= 0 || h <= 0) return
            val wf = w.toFloat()
            val hf = h.toFloat()
            val d = resources.displayMetrics.density
            val r = 14f * d
            sheetRect.set(0.5f * d, 0.5f * d, wf - 0.5f * d, hf - 0.5f * d)
            clipPath.reset()
            clipPath.addRoundRect(sheetRect, r, r, Path.Direction.CW)

            sheetBgPaint.shader = LinearGradient(
                0f, 0f, 0f, hf,
                intArrayOf(
                    Color.argb(145, 22, 28, 42),
                    Color.argb(175, 10, 14, 22),
                    Color.argb(190, 7, 10, 16)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            sheetRimPaint.strokeWidth = 1.0f * d
            sheetRimPaint.shader = LinearGradient(
                0f, 0f, wf, hf,
                intArrayOf(
                    ColorUtils.setAlphaComponent(highlightColor, 72),
                    ColorUtils.setAlphaComponent(accentColor, 118),
                    ColorUtils.setAlphaComponent(secondaryColor, 84)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            topHighlightPaint.strokeWidth = 1.0f * d
            topHighlightPaint.color = Color.argb(56, 255, 255, 255)
            axisPaint.strokeWidth = 1.0f * d
            axisPaint.color = ColorUtils.setAlphaComponent(highlightColor, 46)
            gridPaint.strokeWidth = 0.8f * d
            gridPaint.color = ColorUtils.setAlphaComponent(highlightColor, 22)

            barActivePaint.shader = LinearGradient(
                0f, hf * 0.14f, wf, hf * 0.86f,
                intArrayOf(accentColor, secondaryColor, highlightColor),
                floatArrayOf(0f, 0.62f, 1f),
                Shader.TileMode.CLAMP
            )
            barIdlePaint.color = ColorUtils.setAlphaComponent(accentColor, 58)

            headLinePaint.strokeWidth = 1.8f * d
            headLinePaint.color = highlightColor

            val glowR = (hf * 0.42f).coerceAtLeast(1f)
            headGlowShader = RadialGradient(
                0f, hf * 0.5f, glowR,
                intArrayOf(
                    ColorUtils.setAlphaComponent(highlightColor, 130),
                    ColorUtils.setAlphaComponent(accentColor, 70),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.4f, 1f),
                Shader.TileMode.CLAMP
            )
            headGlowPaint.shader = headGlowShader
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val d = resources.displayMetrics.density
            val r = 14f * d
            val cy = h * 0.5f
            val padX = 12f * d
            val usableW = (w - padX * 2f).coerceAtLeast(1f)
            val maxHalfH = h * 0.37f

            // Glass sheet surface & clip
            canvas.drawRoundRect(sheetRect, r, r, sheetBgPaint)
            val save = canvas.save()
            canvas.clipPath(clipPath)

            // Studio horizontal axis and vertical grid ticks
            canvas.drawLine(0f, cy, w, cy, axisPaint)
            val gridSteps = 8
            for (g in 1 until gridSteps) {
                val gx = padX + (usableW * g / gridSteps.toFloat())
                canvas.drawLine(gx, h * 0.16f, gx, h * 0.84f, gridPaint)
            }

            // Dual layered silk harmonic wave ribbons
            wavePathA.reset()
            wavePathB.reset()
            val sampleSteps = 44
            for (s in 0..sampleSteps) {
                val t = s.toFloat() / sampleSteps.toFloat()
                val x = padX + t * usableW
                val env = sin(t * PI).toFloat()
                val yA = cy + sin((t * 10.5f - phase * 4.0f) * PI).toFloat() * maxHalfH * 0.70f * env
                val yB = cy - sin((t * 7.8f + phase * 3.0f) * PI).toFloat() * maxHalfH * 0.48f * env
                if (s == 0) {
                    wavePathA.moveTo(x, yA)
                    wavePathB.moveTo(x, yB)
                } else {
                    wavePathA.lineTo(x, yA)
                    wavePathB.lineTo(x, yB)
                }
            }
            ribbonPaint.strokeWidth = 1.6f * d
            ribbonPaint.color = ColorUtils.setAlphaComponent(accentColor, 82)
            canvas.drawPath(wavePathA, ribbonPaint)
            ribbonPaint.strokeWidth = 1.2f * d
            ribbonPaint.color = ColorUtils.setAlphaComponent(secondaryColor, 95)
            canvas.drawPath(wavePathB, ribbonPaint)

            // 36 mirror-symmetrical audio waveform bars
            val slotW = usableW / barCount.toFloat()
            val barW = (slotW * 0.56f).coerceIn(1.8f * d, 4.4f * d)
            val activeLimitX = padX + usableW * progress

            for (i in 0 until barCount) {
                val t = i.toFloat() / (barCount - 1).coerceAtLeast(1)
                val cxBar = padX + (i + 0.5f) * slotW
                val liveWave = 0.72f + 0.28f * sin((phase * 2.0 * PI) + i * 0.52).toFloat()
                val halfH = (barEnvelope[i] * liveWave * maxHalfH).coerceAtLeast(2.2f * d)
                barRect.set(cxBar - barW * 0.5f, cy - halfH, cxBar + barW * 0.5f, cy + halfH)
                val isLit = cxBar <= activeLimitX || progress >= 0.995f
                val corner = barW * 0.5f
                canvas.drawRoundRect(barRect, corner, corner, if (isLit) barActivePaint else barIdlePaint)
            }

            // Luminous vertical playhead scan-line tracking progress
            if (progress > 0.01f && progress < 0.999f) {
                val px = activeLimitX
                headGlowShader?.let { shader ->
                    headGlowMatrix.setTranslate(px, 0f)
                    shader.setLocalMatrix(headGlowMatrix)
                }
                canvas.drawCircle(px, cy, h * 0.42f, headGlowPaint)
                canvas.drawLine(px, h * 0.11f, px, h * 0.89f, headLinePaint)
            }

            // Crisp top glass specular sheen line
            canvas.drawLine(r, 1.4f * d, w - r, 1.4f * d, topHighlightPaint)
            canvas.restoreToCount(save)

            // Crisp outer glass bevel border
            canvas.drawRoundRect(sheetRect, r, r, sheetRimPaint)
        }
    }

    companion object {
        private val GOLD_DEEP = Color.parseColor("#9E6814")
        private val GOLD_MID = Color.parseColor("#E5B84B")
        private val GOLD_BRIGHT = Color.parseColor("#FFF2BE")
    }
}
