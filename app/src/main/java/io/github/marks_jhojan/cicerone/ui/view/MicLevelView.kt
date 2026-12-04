package io.github.marks_jhojan.cicerone.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.marks_jhojan.cicerone.R
import kotlin.math.sin

/**
 * Barras que siguen el volumen del micrófono mientras Temi escucha (feedback de "te estoy oyendo").
 * [level] llega 0..1 desde SpeechInput; se suaviza para que no parpadee.
 */
class MicLevelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val red = ContextCompat.getColor(context, R.color.ruby)
    private val idle = ContextCompat.getColor(context, R.color.text_secondary)
    private val rect = RectF()
    private var smooth = 0f

    var listening: Boolean = false
        set(value) {
            field = value
            if (!value) smooth = 0f
            invalidate()
        }

    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        smooth += (level - smooth) * 0.35f
        val bars = BARS
        val gap = width / (bars * 3f)
        val barW = (width - gap * (bars - 1)) / bars
        val t = System.currentTimeMillis() / 140.0
        for (i in 0 until bars) {
            // Las barras centrales suben más; una ondulación leve las mantiene vivas
            val center = 1f - kotlin.math.abs(i - (bars - 1) / 2f) / bars
            val wobble = 0.12f * (0.5f + 0.5f * sin(t + i).toFloat())
            val k = if (listening) (0.12f + smooth * 1.6f * center + wobble).coerceIn(0.1f, 1f) else 0.1f
            val h = height * k
            val x = i * (barW + gap)
            rect.set(x, (height - h) / 2f, x + barW, (height + h) / 2f)
            paint.color = if (listening) ColorUtils.blendARGB(red, 0xFFFFFFFF.toInt(), 0.15f * center) else idle
            canvas.drawRoundRect(rect, barW / 2f, barW / 2f, paint)
        }
        if (listening) postInvalidateOnAnimation()
    }

    private companion object {
        const val BARS = 9
    }
}
