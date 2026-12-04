package io.github.marks_jhojan.cicerone.ui.view

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.marks_jhojan.cicerone.R
import kotlin.math.min

/**
 * Rostro de Temi dibujado en código (decisión de diseño: nítido a cualquier resolución,
 * sin decodificar GIF). Medidas en px de diseño sobre un lienzo de 820 × 820:
 * ojos 180 × 260 separados 150, boca 220 × 14 a 72 px bajo los ojos,
 * anillo exterior punteado (1 vuelta/60 s) y anillo interior inverso (1 vuelta/90 s).
 * Parpadeo cada 5 s. El halo se pre-renderiza en un bitmap para no usar capa software.
 */
class TemiFaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var eyeColor: Int = ContextCompat.getColor(context, R.color.accent_cyan)
        set(value) {
            field = value
            eyePaint.color = value
            mouthPaint.color = ColorUtils.setAlphaComponent(value, 89)
            glow = null
            invalidate()
        }

    private val cyan = ContextCompat.getColor(context, R.color.accent_cyan)
    private val ruby = ContextCompat.getColor(context, R.color.ruby)

    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = eyeColor }
    private val mouthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(eyeColor, 89)
    }
    private val outerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ColorUtils.setAlphaComponent(cyan, 46)
    }
    private val innerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ColorUtils.setAlphaComponent(cyan, 26)
    }
    private val arcTop = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ColorUtils.setAlphaComponent(cyan, 140)
    }
    private val arcBottom = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ColorUtils.setAlphaComponent(ruby, 115)
    }

    private var scale = 1f
    private val eyeRect = RectF()
    private val tmp = RectF()
    private var glow: Bitmap? = null
    private var glowPad = 0f

    private var outerAngle = 0f
    private var innerAngle = 0f
    private var blink = 1f

    private val animator = TimeAnimator().apply {
        setTimeListener { _, total, _ ->
            outerAngle = (total % 60_000L) / 60_000f * 360f
            innerAngle = -(total % 90_000L) / 90_000f * 360f
            blink = blinkScale(total % 5_000L / 5_000f)
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        scale = min(w, h) / DESIGN
        outerRing.strokeWidth = 2f * scale
        outerRing.pathEffect = DashPathEffect(floatArrayOf(10f * scale, 8f * scale), 0f)
        innerRing.strokeWidth = maxOf(1f, 1f * scale)
        arcTop.strokeWidth = maxOf(1.5f, 2f * scale)
        arcBottom.strokeWidth = maxOf(1.5f, 2f * scale)
        glow?.recycle()
        glow = null
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val s = scale

        // Anillos
        canvas.save()
        canvas.rotate(outerAngle, cx, cy)
        val rOuter = DESIGN / 2f * s - outerRing.strokeWidth
        canvas.drawCircle(cx, cy, rOuter, outerRing)
        canvas.restore()

        val rInner = (DESIGN / 2f - 70f) * s
        tmp.set(cx - rInner, cy - rInner, cx + rInner, cy + rInner)
        canvas.save()
        canvas.rotate(innerAngle, cx, cy)
        canvas.drawCircle(cx, cy, rInner, innerRing)
        canvas.drawArc(tmp, 225f, 90f, false, arcTop)
        canvas.drawArc(tmp, 45f, 90f, false, arcBottom)
        canvas.restore()

        // Ojos + boca centrados como bloque (260 + 72 + 14 = 346)
        val eyeW = 180f * s
        val eyeH = 260f * s
        val gap = 150f * s
        val top = cy - 346f * s / 2f
        val eyeCy = top + eyeH / 2f
        val g = glow ?: buildGlow(eyeW, eyeH).also { glow = it }

        canvas.save()
        canvas.scale(1f, blink, cx, eyeCy)
        for (left in floatArrayOf(cx - gap / 2f - eyeW, cx + gap / 2f)) {
            canvas.drawBitmap(g, left - glowPad, top - glowPad, null)
            eyeRect.set(left, top, left + eyeW, top + eyeH)
            canvas.drawRoundRect(eyeRect, eyeW / 2f, eyeW / 2f, eyePaint)
        }
        canvas.restore()

        val mouthW = 220f * s
        val mouthH = 14f * s
        val mouthTop = top + eyeH + 72f * s
        tmp.set(cx - mouthW / 2f, mouthTop, cx + mouthW / 2f, mouthTop + mouthH)
        canvas.drawRoundRect(tmp, mouthH / 2f, mouthH / 2f, mouthPaint)
    }

    private fun buildGlow(eyeW: Float, eyeH: Float): Bitmap {
        val radius = maxOf(1f, 36f * scale)
        glowPad = radius * 2f
        val bw = (eyeW + glowPad * 2).toInt().coerceAtLeast(1)
        val bh = (eyeH + glowPad * 2).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(eyeColor, 140)
            maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
        }
        val r = RectF(glowPad, glowPad, glowPad + eyeW, glowPad + eyeH)
        Canvas(bmp).drawRoundRect(r, eyeW / 2f, eyeW / 2f, paint)
        return bmp
    }

    /** Curva del prototipo en CSS: 0–90 % abierto, 94 % cerrado (0,08), 100 % abierto. */
    private fun blinkScale(f: Float): Float = when {
        f < 0.90f -> 1f
        f < 0.94f -> 1f - (f - 0.90f) / 0.04f * 0.92f
        else -> 0.08f + (f - 0.94f) / 0.06f * 0.92f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        glow?.recycle()
        glow = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            if (!animator.isStarted) animator.start()
        } else {
            animator.cancel()
        }
    }

    private companion object {
        const val DESIGN = 820f
    }
}
