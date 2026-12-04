package io.github.marks_jhojan.cicerone.ui.view

import android.animation.TimeAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import io.github.marks_jhojan.cicerone.R
import kotlin.math.PI
import kotlin.math.cos

/** 4 barras de voz (8 × 40 px de diseño, separación 6) animadas solo mientras Temi habla. */
class VoiceBarsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent_cyan)
    }
    private val rect = RectF()
    private var t = 0L

    private val animator = TimeAnimator().apply {
        setTimeListener { _, total, _ ->
            t = total
            invalidate()
        }
    }

    var active: Boolean = false
        set(value) {
            field = value
            if (value && isAttachedToWindow) animator.start() else animator.cancel()
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val unit = height / 40f
        val barW = 8f * unit
        val gap = 6f * unit
        val total = 4 * barW + 3 * gap
        var x = (width - total) / 2f
        for (i in 0 until 4) {
            val phase = ((t - i * 150L).mod(900L)) / 900f
            val k = if (active) 0.3f + 0.7f * (0.5f - 0.5f * cos(2 * PI * phase).toFloat()) else 0.3f
            val h = height * k
            rect.set(x, height - h, x + barW, height.toFloat())
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
            x += barW + gap
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
