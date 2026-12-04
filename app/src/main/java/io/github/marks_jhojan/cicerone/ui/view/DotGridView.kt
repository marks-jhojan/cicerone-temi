package io.github.marks_jhojan.cicerone.ui.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.marks_jhojan.cicerone.R
import kotlin.math.roundToInt

/** Retícula de puntos del fondo: radio 1,5 px cada 48 px de diseño, #94A3B8 al 10 %. */
class DotGridView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotColor = ColorUtils.setAlphaComponent(
        ContextCompat.getColor(context, R.color.text_secondary), 26
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0) return
        val s = w / 1920f
        val cell = (48f * s).roundToInt().coerceAtLeast(4)
        val tile = Bitmap.createBitmap(cell, cell, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
        Canvas(tile).drawCircle(cell / 2f, cell / 2f, maxOf(1f, 1.5f * s), p)
        paint.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    override fun onDraw(canvas: Canvas) {
        if (paint.shader == null) return
        canvas.drawPaint(paint)
    }
}
