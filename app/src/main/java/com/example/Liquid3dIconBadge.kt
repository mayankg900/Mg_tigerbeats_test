package com.example

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.TypedValue
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Glossy 3D metallic-glass squircle icon badges for TigerBeats' Liquid 3D sidebar & navigation.
 * Rendered procedurally with multi-stop gradients, beveled rim highlights, glass dome sheen,
 * and shadowed vector glyphs so every icon looks sculpted & razor-sharp at every screen DPI.
 */
enum class Liquid3dIconKind(
    val topColor: Int,
    val bottomColor: Int,
    val rimColor: Int,
    val glowColor: Int
) {
    ACCOUNT(0xFF38BDF8.toInt(), 0xFF0369A1.toInt(), 0xFFBAE6FD.toInt(), 0xFF0EA5E9.toInt()),
    SIGN_OUT(0xFFFB7185.toInt(), 0xFF9F1239.toInt(), 0xFFFECDD3.toInt(), 0xFFF43F5E.toInt()),
    PIP_AUDIO(0xFF2DD4BF.toInt(), 0xFF0F766E.toInt(), 0xFF99F6E4.toInt(), 0xFF14B8A6.toInt()),
    DESKTOP(0xFF60A5FA.toInt(), 0xFF1D4ED8.toInt(), 0xFFBFDBFE.toInt(), 0xFF3B82F6.toInt()),
    MOBILE(0xFF38BDF8.toInt(), 0xFF0C4A6E.toInt(), 0xFFE0F2FE.toInt(), 0xFF0284C7.toInt()),
    STUDIO_DAW(0xFFA78BFA.toInt(), 0xFF4C1D95.toInt(), 0xFFDDD6FE.toInt(), 0xFF8B5CF6.toInt()),
    CINEMA(0xFFF472B6.toInt(), 0xFF9D174D.toInt(), 0xFFFBCFE8.toInt(), 0xFFEC4899.toInt()),
    SYSTEM_AUDIO(0xFF34D399.toInt(), 0xFF065F46.toInt(), 0xFFA7F3D0.toInt(), 0xFF10B981.toInt()),
    PRIVATE_VAULT(0xFFC084FC.toInt(), 0xFF4C1D95.toInt(), 0xFFF3E8FF.toInt(), 0xFFA855F7.toInt()),
    LOCK_PRIVATE(0xFF818CF8.toInt(), 0xFF312E81.toInt(), 0xFFE0E7FF.toInt(), 0xFF6366F1.toInt()),
    AD_SHIELD(0xFF34D399.toInt(), 0xFF047857.toInt(), 0xFFD1FAE5.toInt(), 0xFF10B981.toInt()),
    FAST_ENGINE(0xFFFBBF24.toInt(), 0xFFB45309.toInt(), 0xFFFEF3C7.toInt(), 0xFFF59E0B.toInt()),
    CLEAR_SWEEP(0xFFFB923C.toInt(), 0xFF9A3412.toInt(), 0xFFFFEDD5.toInt(), 0xFFF97316.toInt()),
    YOUTUBE(0xFFFF4D6D.toInt(), 0xFF991B1B.toInt(), 0xFFFFCDD2.toInt(), 0xFFEF4444.toInt()),
    YT_MUSIC(0xFFF43F5E.toInt(), 0xFF881337.toInt(), 0xFFFFE4E6.toInt(), 0xFFE11D48.toInt()),
    SOUNDCLOUD(0xFFFB923C.toInt(), 0xFFC2410C.toInt(), 0xFFFFEDD5.toInt(), 0xFFF97316.toInt()),
    ARCHIVE(0xFFCBD5E1.toInt(), 0xFF334155.toInt(), 0xFFF1F5F9.toInt(), 0xFF64748B.toInt()),
    BROWSER_TAB(0xFF38BDF8.toInt(), 0xFF1E3A8A.toInt(), 0xFFBAE6FD.toInt(), 0xFF0EA5E9.toInt()),
    NAV_BACK(0xFF64748B.toInt(), 0xFF1E293B.toInt(), 0xFFCBD5E1.toInt(), 0xFF475569.toInt()),
    NAV_FORWARD(0xFF64748B.toInt(), 0xFF1E293B.toInt(), 0xFFCBD5E1.toInt(), 0xFF475569.toInt()),
    NAV_RELOAD(0xFF38BDF8.toInt(), 0xFF0F766E.toInt(), 0xFFBAE6FD.toInt(), 0xFF06B6D4.toInt()),
    TAB_HOME(0xFF60A5FA.toInt(), 0xFF1E3A8A.toInt(), 0xFFDBEAFE.toInt(), 0xFF3B82F6.toInt()),
    TAB_SHORTS(0xFFFF4D6D.toInt(), 0xFF9F1239.toInt(), 0xFFFFCDD2.toInt(), 0xFFF43F5E.toInt()),
    TAB_SUBS(0xFF34D399.toInt(), 0xFF065F46.toInt(), 0xFFD1FAE5.toInt(), 0xFF10B981.toInt()),
    TAB_LIBRARY(0xFFFBBF24.toInt(), 0xFF92400E.toInt(), 0xFFFEF3C7.toInt(), 0xFFF59E0B.toInt()),
    NAV_MENU(0xFF818CF8.toInt(), 0xFF312E81.toInt(), 0xFFE0E7FF.toInt(), 0xFF6366F1.toInt()),
    SEARCH_GLASS(0xFF38BDF8.toInt(), 0xFF0284C7.toInt(), 0xFFE0F2FE.toInt(), 0xFF0EA5E9.toInt()),
    CLEAR_X(0xFF94A3B8.toInt(), 0xFF334155.toInt(), 0xFFE2E8F0.toInt(), 0xFF64748B.toInt()),
    GO_ARROW(0xFFFB7185.toInt(), 0xFFBE123C.toInt(), 0xFFFFE4E6.toInt(), 0xFFF43F5E.toInt()),
    SHIELD_OFF(0xFF64748B.toInt(), 0xFF1E293B.toInt(), 0xFFCBD5E1.toInt(), 0xFF475569.toInt())
}

class Liquid3dIconBadgeDrawable(
    private val context: Context,
    private val kind: Liquid3dIconKind,
    private val sizeDp: Float = 36f
) : Drawable() {

    private val sizePx: Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        sizeDp,
        context.resources.displayMetrics
    ).toInt().coerceAtLeast(24)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shadowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 0, 0, 0)
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shadowStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val accentFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = kind.bottomColor
        style = Paint.Style.FILL
    }
    private val accentStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = kind.bottomColor
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val tmpRect = RectF()
    private val path = Path()

    // Cached shaders keyed by (width, height) to prevent GC churn every frame
    private var lastW = -1f
    private var lastH = -1f
    private var glowShader: Shader? = null
    private var bodyShader: Shader? = null
    private var domeShader: Shader? = null
    private var bounceShader: Shader? = null
    private var rimShader: Shader? = null
    private var glyphShader: Shader? = null

    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().takeIf { it > 0f } ?: sizePx.toFloat()
        val h = b.height().toFloat().takeIf { it > 0f } ?: sizePx.toFloat()
        if (w <= 1f || h <= 1f) return
        val s = min(w, h)
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val pad = s * 0.08f
        val left = cx - s / 2f + pad
        val top = cy - s / 2f + pad * 0.7f
        val right = cx + s / 2f - pad
        val bottom = cy + s / 2f - pad * 1.15f
        val corner = (right - left) * 0.30f

        val gcx = (left + right) * 0.5f
        val gcy = (top + bottom) * 0.5f
        val gs = min(right - left, bottom - top) * 0.54f

        if (w != lastW || h != lastH) {
            lastW = w
            lastH = h
            glowShader = RadialGradient(
                cx, cy + s * 0.14f, s * 0.50f,
                intArrayOf(
                    Color.argb(120, Color.red(kind.glowColor), Color.green(kind.glowColor), Color.blue(kind.glowColor)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            bodyShader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(kind.topColor, mix(kind.topColor, kind.bottomColor, 0.45f), kind.bottomColor),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            domeShader = LinearGradient(
                left, top, left, top + (bottom - top) * 0.52f,
                intArrayOf(Color.argb(145, 255, 255, 255), Color.argb(28, 255, 255, 255), Color.TRANSPARENT),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            bounceShader = LinearGradient(
                left, bottom - (bottom - top) * 0.25f, left, bottom,
                intArrayOf(Color.TRANSPARENT, Color.argb(85, 255, 255, 255)),
                null,
                Shader.TileMode.CLAMP
            )
            rimShader = LinearGradient(
                left, top, left, bottom,
                intArrayOf(
                    Color.argb(220, Color.red(kind.rimColor), Color.green(kind.rimColor), Color.blue(kind.rimColor)),
                    Color.argb(70, 255, 255, 255),
                    Color.argb(110, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            glyphShader = LinearGradient(
                gcx, gcy - gs * 0.55f, gcx, gcy + gs * 0.55f,
                intArrayOf(Color.WHITE, Color.argb(238, 241, 245, 249)),
                null,
                Shader.TileMode.CLAMP
            )
        }

        // 1) Soft ambient colored glow beneath the raised 3D tile
        paint.style = Paint.Style.FILL
        paint.shader = glowShader
        canvas.drawCircle(cx, cy + s * 0.12f, s * 0.49f, paint)
        paint.shader = null

        // 2) Lower extruded 3D thickness lip (gives true tactile depth)
        rect.set(left, top + s * 0.065f, right, bottom + s * 0.065f)
        paint.color = darken(kind.bottomColor, 0.55f)
        canvas.drawRoundRect(rect, corner, corner, paint)

        // 3) Main sculpted metallic gradient body
        rect.set(left, top, right, bottom)
        paint.shader = bodyShader
        canvas.drawRoundRect(rect, corner, corner, paint)
        paint.shader = null

        // 4) Glossy curved top glass dome reflection
        canvas.save()
        path.reset()
        path.addRoundRect(rect, corner, corner, Path.Direction.CW)
        canvas.clipPath(path)

        paint.shader = domeShader
        tmpRect.set(left - s * 0.10f, top - s * 0.06f, right + s * 0.10f, top + (bottom - top) * 0.54f)
        canvas.drawOval(tmpRect, paint)

        // Bottom inner bounce rim-light
        paint.shader = bounceShader
        canvas.drawRect(left, bottom - (bottom - top) * 0.25f, right, bottom, paint)
        paint.shader = null
        canvas.restore()

        // 5) Metallic outer specular rim bevel
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (s * 0.036f).coerceAtLeast(1.2f)
        paint.shader = rimShader
        canvas.drawRoundRect(rect, corner, corner, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL

        // 6) Centered sculpted glyph with soft drop shadow
        val strokeW = (gs * 0.16f).coerceAtLeast(1.5f)
        strokePaint.strokeWidth = strokeW
        shadowStrokePaint.strokeWidth = strokeW
        accentStrokePaint.strokeWidth = strokeW

        // Shadow pass
        canvas.save()
        canvas.translate(0f, gs * 0.075f)
        drawGlyph(canvas, gcx, gcy, gs, shadowFillPaint, shadowStrokePaint, isShadow = true)
        canvas.restore()

        // Crisp white metallic foreground pass
        glyphPaint.shader = glyphShader
        strokePaint.shader = glyphShader
        drawGlyph(canvas, gcx, gcy, gs, glyphPaint, strokePaint, isShadow = false)
        glyphPaint.shader = null
        strokePaint.shader = null
    }

    private fun drawGlyph(
        c: Canvas,
        cx: Float,
        cy: Float,
        s: Float,
        fill: Paint,
        stroke: Paint,
        isShadow: Boolean
    ) {
        val fillMode = Paint.Style.FILL
        val strokeMode = Paint.Style.STROKE
        fill.style = fillMode
        stroke.style = strokeMode
        val r = s * 0.5f

        when (kind) {
            Liquid3dIconKind.ACCOUNT -> {
                c.drawCircle(cx, cy - r * 0.34f, r * 0.36f, fill)
                tmpRect.set(cx - r * 0.72f, cy + r * 0.10f, cx + r * 0.72f, cy + r * 1.15f)
                c.drawArc(tmpRect, 180f, 180f, true, fill)
            }
            Liquid3dIconKind.SIGN_OUT -> {
                tmpRect.set(cx - r * 0.76f, cy - r * 0.72f, cx + r * 0.10f, cy + r * 0.72f)
                c.drawRoundRect(tmpRect, r * 0.18f, r * 0.18f, stroke)
                c.drawLine(cx - r * 0.18f, cy, cx + r * 0.78f, cy, stroke)
                c.drawLine(cx + r * 0.44f, cy - r * 0.34f, cx + r * 0.78f, cy, stroke)
                c.drawLine(cx + r * 0.44f, cy + r * 0.34f, cx + r * 0.78f, cy, stroke)
            }
            Liquid3dIconKind.PIP_AUDIO -> {
                // Sculpted headphones arch + earcups
                tmpRect.set(cx - r * 0.72f, cy - r * 0.66f, cx + r * 0.72f, cy + r * 0.62f)
                c.drawArc(tmpRect, 180f, 180f, false, stroke)
                tmpRect.set(cx - r * 0.84f, cy - r * 0.05f, cx - r * 0.44f, cy + r * 0.68f)
                c.drawRoundRect(tmpRect, r * 0.18f, r * 0.18f, fill)
                tmpRect.set(cx + r * 0.44f, cy - r * 0.05f, cx + r * 0.84f, cy + r * 0.68f)
                c.drawRoundRect(tmpRect, r * 0.18f, r * 0.18f, fill)
            }
            Liquid3dIconKind.DESKTOP -> {
                tmpRect.set(cx - r * 0.82f, cy - r * 0.62f, cx + r * 0.82f, cy + r * 0.38f)
                c.drawRoundRect(tmpRect, r * 0.16f, r * 0.16f, stroke)
                c.drawLine(cx, cy + r * 0.38f, cx, cy + r * 0.68f, stroke)
                c.drawLine(cx - r * 0.38f, cy + r * 0.68f, cx + r * 0.38f, cy + r * 0.68f, stroke)
            }
            Liquid3dIconKind.MOBILE -> {
                tmpRect.set(cx - r * 0.48f, cy - r * 0.80f, cx + r * 0.48f, cy + r * 0.80f)
                c.drawRoundRect(tmpRect, r * 0.20f, r * 0.20f, stroke)
                c.drawCircle(cx, cy + r * 0.50f, r * 0.10f, fill)
            }
            Liquid3dIconKind.STUDIO_DAW -> {
                val xs = floatArrayOf(cx - r * 0.56f, cx, cx + r * 0.56f)
                val knobY = floatArrayOf(cy - r * 0.26f, cy + r * 0.22f, cy - r * 0.08f)
                for (i in 0..2) {
                    c.drawLine(xs[i], cy - r * 0.74f, xs[i], cy + r * 0.74f, stroke)
                    c.drawCircle(xs[i], knobY[i], r * 0.20f, fill)
                }
            }
            Liquid3dIconKind.CINEMA -> {
                tmpRect.set(cx - r * 0.82f, cy - r * 0.56f, cx + r * 0.82f, cy + r * 0.58f)
                c.drawRoundRect(tmpRect, r * 0.20f, r * 0.20f, stroke)
                path.reset()
                path.moveTo(cx - r * 0.18f, cy - r * 0.28f)
                path.lineTo(cx + r * 0.34f, cy)
                path.lineTo(cx - r * 0.18f, cy + r * 0.28f)
                path.close()
                c.drawPath(path, fill)
            }
            Liquid3dIconKind.SYSTEM_AUDIO -> {
                path.reset()
                path.moveTo(cx - r * 0.76f, cy - r * 0.26f)
                path.lineTo(cx - r * 0.38f, cy - r * 0.26f)
                path.lineTo(cx + r * 0.02f, cy - r * 0.64f)
                path.lineTo(cx + r * 0.02f, cy + r * 0.64f)
                path.lineTo(cx - r * 0.38f, cy + r * 0.26f)
                path.lineTo(cx - r * 0.76f, cy + r * 0.26f)
                path.close()
                c.drawPath(path, fill)
                tmpRect.set(cx - r * 0.08f, cy - r * 0.36f, cx + r * 0.44f, cy + r * 0.36f)
                c.drawArc(tmpRect, -55f, 110f, false, stroke)
                tmpRect.set(cx - r * 0.16f, cy - r * 0.64f, cx + r * 0.80f, cy + r * 0.64f)
                c.drawArc(tmpRect, -55f, 110f, false, stroke)
            }
            Liquid3dIconKind.PRIVATE_VAULT -> {
                // Stealth hat & mask silhouette
                c.drawLine(cx - r * 0.84f, cy - r * 0.16f, cx + r * 0.84f, cy - r * 0.16f, stroke)
                path.reset()
                path.moveTo(cx - r * 0.56f, cy - r * 0.16f)
                path.lineTo(cx - r * 0.38f, cy - r * 0.72f)
                path.lineTo(cx + r * 0.38f, cy - r * 0.72f)
                path.lineTo(cx + r * 0.56f, cy - r * 0.16f)
                path.close()
                c.drawPath(path, fill)
                c.drawCircle(cx - r * 0.34f, cy + r * 0.32f, r * 0.25f, stroke)
                c.drawCircle(cx + r * 0.34f, cy + r * 0.32f, r * 0.25f, stroke)
                c.drawLine(cx - r * 0.10f, cy + r * 0.30f, cx + r * 0.10f, cy + r * 0.30f, stroke)
            }
            Liquid3dIconKind.LOCK_PRIVATE -> {
                tmpRect.set(cx - r * 0.38f, cy - r * 0.74f, cx + r * 0.38f, cy + r * 0.04f)
                c.drawArc(tmpRect, 180f, 180f, false, stroke)
                tmpRect.set(cx - r * 0.60f, cy - r * 0.18f, cx + r * 0.60f, cy + r * 0.74f)
                c.drawRoundRect(tmpRect, r * 0.22f, r * 0.22f, fill)
                if (!isShadow) {
                    c.drawCircle(cx, cy + r * 0.22f, r * 0.12f, accentFillPaint)
                }
            }
            Liquid3dIconKind.AD_SHIELD -> {
                path.reset()
                path.moveTo(cx, cy - r * 0.80f)
                path.lineTo(cx + r * 0.70f, cy - r * 0.46f)
                path.lineTo(cx + r * 0.56f, cy + r * 0.26f)
                path.quadTo(cx + r * 0.36f, cy + r * 0.62f, cx, cy + r * 0.84f)
                path.quadTo(cx - r * 0.36f, cy + r * 0.62f, cx - r * 0.56f, cy + r * 0.26f)
                path.lineTo(cx - r * 0.70f, cy - r * 0.46f)
                path.close()
                c.drawPath(path, fill)
                if (!isShadow) {
                    accentStrokePaint.strokeWidth = stroke.strokeWidth * 1.15f
                    c.drawLine(cx - r * 0.28f, cy + r * 0.04f, cx - r * 0.06f, cy + r * 0.28f, accentStrokePaint)
                    c.drawLine(cx - r * 0.06f, cy + r * 0.28f, cx + r * 0.34f, cy - r * 0.20f, accentStrokePaint)
                }
            }
            Liquid3dIconKind.FAST_ENGINE -> {
                path.reset()
                path.moveTo(cx + r * 0.18f, cy - r * 0.84f)
                path.lineTo(cx - r * 0.58f, cy + r * 0.08f)
                path.lineTo(cx - r * 0.02f, cy + r * 0.08f)
                path.lineTo(cx - r * 0.22f, cy + r * 0.84f)
                path.lineTo(cx + r * 0.58f, cy - r * 0.12f)
                path.lineTo(cx + r * 0.02f, cy - r * 0.12f)
                path.close()
                c.drawPath(path, fill)
            }
            Liquid3dIconKind.CLEAR_SWEEP -> {
                // 4-point sparkle + clean sweep lines
                path.reset()
                path.moveTo(cx, cy - r * 0.76f)
                path.quadTo(cx + r * 0.10f, cy - r * 0.10f, cx + r * 0.76f, cy)
                path.quadTo(cx + r * 0.10f, cy + r * 0.10f, cx, cy + r * 0.76f)
                path.quadTo(cx - r * 0.10f, cy + r * 0.10f, cx - r * 0.76f, cy)
                path.quadTo(cx - r * 0.10f, cy - r * 0.10f, cx, cy - r * 0.76f)
                path.close()
                c.drawPath(path, fill)
                c.drawCircle(cx + r * 0.58f, cy - r * 0.56f, r * 0.14f, fill)
            }
            Liquid3dIconKind.YOUTUBE -> {
                tmpRect.set(cx - r * 0.84f, cy - r * 0.58f, cx + r * 0.84f, cy + r * 0.58f)
                c.drawRoundRect(tmpRect, r * 0.30f, r * 0.30f, fill)
                if (!isShadow) {
                    path.reset()
                    path.moveTo(cx - r * 0.18f, cy - r * 0.28f)
                    path.lineTo(cx + r * 0.30f, cy)
                    path.lineTo(cx - r * 0.18f, cy + r * 0.28f)
                    path.close()
                    c.drawPath(path, accentFillPaint)
                }
            }
            Liquid3dIconKind.YT_MUSIC -> {
                c.drawCircle(cx, cy, r * 0.74f, stroke)
                c.drawCircle(cx, cy, r * 0.42f, stroke)
                path.reset()
                path.moveTo(cx - r * 0.10f, cy - r * 0.18f)
                path.lineTo(cx + r * 0.22f, cy)
                path.lineTo(cx - r * 0.10f, cy + r * 0.18f)
                path.close()
                c.drawPath(path, fill)
            }
            Liquid3dIconKind.SOUNDCLOUD -> {
                // Cloud silhouette
                c.drawCircle(cx - r * 0.42f, cy + r * 0.14f, r * 0.30f, fill)
                c.drawCircle(cx - r * 0.04f, cy - r * 0.16f, r * 0.38f, fill)
                c.drawCircle(cx + r * 0.42f, cy + r * 0.10f, r * 0.34f, fill)
                tmpRect.set(cx - r * 0.52f, cy + r * 0.08f, cx + r * 0.52f, cy + r * 0.44f)
                c.drawRoundRect(tmpRect, r * 0.14f, r * 0.14f, fill)
            }
            Liquid3dIconKind.ARCHIVE -> {
                // Classical museum pediment + columns
                path.reset()
                path.moveTo(cx, cy - r * 0.76f)
                path.lineTo(cx + r * 0.80f, cy - r * 0.32f)
                path.lineTo(cx - r * 0.80f, cy - r * 0.32f)
                path.close()
                c.drawPath(path, fill)
                for (dx in floatArrayOf(-0.48f, 0f, 0.48f)) {
                    c.drawLine(cx + r * dx, cy - r * 0.14f, cx + r * dx, cy + r * 0.48f, stroke)
                }
                c.drawLine(cx - r * 0.78f, cy + r * 0.62f, cx + r * 0.78f, cy + r * 0.62f, stroke)
            }
            Liquid3dIconKind.BROWSER_TAB -> {
                c.drawCircle(cx, cy, r * 0.74f, stroke)
                tmpRect.set(cx - r * 0.34f, cy - r * 0.74f, cx + r * 0.34f, cy + r * 0.74f)
                c.drawOval(tmpRect, stroke)
                c.drawLine(cx - r * 0.72f, cy, cx + r * 0.72f, cy, stroke)
            }
            Liquid3dIconKind.NAV_BACK -> {
                c.drawLine(cx + r * 0.56f, cy, cx - r * 0.56f, cy, stroke)
                c.drawLine(cx - r * 0.14f, cy - r * 0.42f, cx - r * 0.56f, cy, stroke)
                c.drawLine(cx - r * 0.14f, cy + r * 0.42f, cx - r * 0.56f, cy, stroke)
            }
            Liquid3dIconKind.NAV_FORWARD -> {
                c.drawLine(cx - r * 0.56f, cy, cx + r * 0.56f, cy, stroke)
                c.drawLine(cx + r * 0.14f, cy - r * 0.42f, cx + r * 0.56f, cy, stroke)
                c.drawLine(cx + r * 0.14f, cy + r * 0.42f, cx + r * 0.56f, cy, stroke)
            }
            Liquid3dIconKind.NAV_RELOAD -> {
                tmpRect.set(cx - r * 0.58f, cy - r * 0.58f, cx + r * 0.58f, cy + r * 0.58f)
                c.drawArc(tmpRect, -40f, 290f, false, stroke)
                val tipX = cx + r * 0.58f * cos(Math.toRadians(-40.0)).toFloat()
                val tipY = cy + r * 0.58f * sin(Math.toRadians(-40.0)).toFloat()
                c.drawLine(tipX, tipY, tipX - r * 0.04f, tipY - r * 0.34f, stroke)
                c.drawLine(tipX, tipY, tipX + r * 0.30f, tipY - r * 0.04f, stroke)
            }
            Liquid3dIconKind.TAB_HOME -> {
                path.reset()
                path.moveTo(cx, cy - r * 0.78f)
                path.lineTo(cx + r * 0.80f, cy - r * 0.08f)
                path.lineTo(cx + r * 0.56f, cy - r * 0.08f)
                path.lineTo(cx + r * 0.56f, cy + r * 0.72f)
                path.lineTo(cx - r * 0.56f, cy + r * 0.72f)
                path.lineTo(cx - r * 0.56f, cy - r * 0.08f)
                path.lineTo(cx - r * 0.80f, cy - r * 0.08f)
                path.close()
                c.drawPath(path, fill)
                if (!isShadow) {
                    tmpRect.set(cx - r * 0.18f, cy + r * 0.22f, cx + r * 0.18f, cy + r * 0.72f)
                    c.drawRoundRect(tmpRect, r * 0.08f, r * 0.08f, accentFillPaint)
                }
            }
            Liquid3dIconKind.TAB_SHORTS -> {
                // Sculpted lightning play diamond
                path.reset()
                path.moveTo(cx + r * 0.18f, cy - r * 0.82f)
                path.lineTo(cx + r * 0.62f, cy - r * 0.28f)
                path.lineTo(cx + r * 0.24f, cy - r * 0.04f)
                path.lineTo(cx + r * 0.60f, cy + r * 0.24f)
                path.lineTo(cx - r * 0.18f, cy + r * 0.84f)
                path.lineTo(cx - r * 0.62f, cy + r * 0.28f)
                path.lineTo(cx - r * 0.24f, cy + r * 0.04f)
                path.lineTo(cx - r * 0.60f, cy - r * 0.24f)
                path.close()
                c.drawPath(path, fill)
            }
            Liquid3dIconKind.TAB_SUBS -> {
                // Stacked feed cards + play notch
                c.drawLine(cx - r * 0.44f, cy - r * 0.68f, cx + r * 0.44f, cy - r * 0.68f, stroke)
                tmpRect.set(cx - r * 0.72f, cy - r * 0.34f, cx + r * 0.72f, cy + r * 0.72f)
                c.drawRoundRect(tmpRect, r * 0.20f, r * 0.20f, fill)
                if (!isShadow) {
                    path.reset()
                    path.moveTo(cx - r * 0.16f, cy - r * 0.04f)
                    path.lineTo(cx + r * 0.26f, cy + r * 0.20f)
                    path.lineTo(cx - r * 0.16f, cy + r * 0.44f)
                    path.close()
                    c.drawPath(path, accentFillPaint)
                }
            }
            Liquid3dIconKind.TAB_LIBRARY -> {
                tmpRect.set(cx - r * 0.56f, cy - r * 0.72f, cx + r * 0.72f, cy + r * 0.42f)
                c.drawRoundRect(tmpRect, r * 0.18f, r * 0.18f, fill)
                c.drawLine(cx - r * 0.76f, cy - r * 0.24f, cx - r * 0.76f, cy + r * 0.72f, stroke)
                c.drawLine(cx - r * 0.76f, cy + r * 0.72f, cx + r * 0.34f, cy + r * 0.72f, stroke)
                if (!isShadow) {
                    accentStrokePaint.strokeWidth = stroke.strokeWidth * 0.9f
                    c.drawLine(cx + r * 0.12f, cy - r * 0.38f, cx + r * 0.12f, cy + r * 0.10f, accentStrokePaint)
                    c.drawCircle(cx - r * 0.02f, cy + r * 0.10f, r * 0.13f, accentFillPaint)
                }
            }
            Liquid3dIconKind.NAV_MENU -> {
                c.drawLine(cx - r * 0.58f, cy - r * 0.42f, cx + r * 0.58f, cy - r * 0.42f, stroke)
                c.drawLine(cx - r * 0.58f, cy, cx + r * 0.38f, cy, stroke)
                c.drawLine(cx - r * 0.58f, cy + r * 0.42f, cx + r * 0.58f, cy + r * 0.42f, stroke)
            }
            Liquid3dIconKind.SEARCH_GLASS -> {
                c.drawCircle(cx - r * 0.14f, cy - r * 0.14f, r * 0.48f, stroke)
                c.drawLine(cx + r * 0.22f, cy + r * 0.22f, cx + r * 0.66f, cy + r * 0.66f, stroke)
            }
            Liquid3dIconKind.CLEAR_X -> {
                c.drawLine(cx - r * 0.42f, cy - r * 0.42f, cx + r * 0.42f, cy + r * 0.42f, stroke)
                c.drawLine(cx + r * 0.42f, cy - r * 0.42f, cx - r * 0.42f, cy + r * 0.42f, stroke)
            }
            Liquid3dIconKind.GO_ARROW -> {
                c.drawLine(cx - r * 0.54f, cy, cx + r * 0.54f, cy, stroke)
                c.drawLine(cx + r * 0.12f, cy - r * 0.42f, cx + r * 0.56f, cy, stroke)
                c.drawLine(cx + r * 0.12f, cy + r * 0.42f, cx + r * 0.56f, cy, stroke)
            }
            Liquid3dIconKind.SHIELD_OFF -> {
                path.reset()
                path.moveTo(cx, cy - r * 0.80f)
                path.lineTo(cx + r * 0.70f, cy - r * 0.46f)
                path.lineTo(cx + r * 0.56f, cy + r * 0.26f)
                path.quadTo(cx + r * 0.36f, cy + r * 0.62f, cx, cy + r * 0.84f)
                path.quadTo(cx - r * 0.36f, cy + r * 0.62f, cx - r * 0.56f, cy + r * 0.26f)
                path.lineTo(cx - r * 0.70f, cy - r * 0.46f)
                path.close()
                c.drawPath(path, fill)
                if (!isShadow) {
                    accentStrokePaint.strokeWidth = stroke.strokeWidth * 1.15f
                    c.drawLine(cx - r * 0.40f, cy - r * 0.34f, cx + r * 0.40f, cy + r * 0.42f, accentStrokePaint)
                }
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        glyphPaint.alpha = alpha
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        glyphPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun darken(color: Int, factor: Float): Int = Color.rgb(
        (Color.red(color) * factor).toInt().coerceIn(0, 255),
        (Color.green(color) * factor).toInt().coerceIn(0, 255),
        (Color.blue(color) * factor).toInt().coerceIn(0, 255)
    )

    private fun mix(c1: Int, c2: Int, t: Float): Int = Color.rgb(
        (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t).toInt().coerceIn(0, 255),
        (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t).toInt().coerceIn(0, 255),
        (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t).toInt().coerceIn(0, 255)
    )
}
