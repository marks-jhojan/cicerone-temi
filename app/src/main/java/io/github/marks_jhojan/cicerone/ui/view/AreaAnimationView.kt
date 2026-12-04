package io.github.marks_jhojan.cicerone.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.pack.Anim
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Animaciones de las áreas dibujadas en código (alternativa a GIF/Lottie):
 * sin recursos binarios, nítidas a cualquier resolución y con consumo de RAM despreciable.
 *
 * - ARM:     manipulador de 2 eslabones con traza del efector final (cinemática directa).
 * - NEURAL:  red neuronal 3-5-5-2 con pulsos viajando por las conexiones.
 * - PCB:     microcontrolador con pistas y señales recorriendo la placa.
 * - ORBITS: órbitas (temas alrededor de un centro).
 * - LINK:    cadena prácticas → titulación → investigación.
 */
class AreaAnimationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var mode: Anim = Anim.ROBOT_ARM
        set(value) {
            field = value
            trail.clear()
            invalidate()
        }

    var accent: Int = ContextCompat.getColor(context, R.color.brand_primary)
        set(value) {
            field = value
            invalidate()
        }

    private val cyan = ContextCompat.getColor(context, R.color.accent_cyan)
    private val green = ContextCompat.getColor(context, R.color.accent_green)
    private val dim = ContextCompat.getColor(context, R.color.text_secondary)
    private val white = ContextCompat.getColor(context, R.color.text_primary)

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()
    private val trail = ArrayDeque<FloatArray>()
    private val start = SystemClock.uptimeMillis()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        when (mode) {
            Anim.ROBOT_ARM -> drawArm(canvas, t)
            Anim.NEURAL_NET -> drawNeural(canvas, t)
            Anim.CIRCUIT -> drawPcb(canvas, t)
            Anim.ORBITS -> drawOrbits(canvas, t)
            Anim.CHAIN -> drawChain(canvas, t)
        }
        if (isShown) postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) invalidate()
    }

    private val s get() = min(width, height).toFloat()

    // ---------- Brazo robótico ----------

    private fun drawArm(c: Canvas, t: Float) {
        val u = s
        val bx = width / 2f
        val by = height * 0.86f
        val l1 = u * 0.34f
        val l2 = u * 0.28f

        // Base y piso
        stroke.color = alpha(dim, 70)
        stroke.strokeWidth = u * 0.006f
        c.drawLine(width * 0.12f, by + u * 0.05f, width * 0.88f, by + u * 0.05f, stroke)
        fill.color = alpha(accent, 60)
        rect.set(bx - u * 0.11f, by - u * 0.02f, bx + u * 0.11f, by + u * 0.05f)
        c.drawRoundRect(rect, u * 0.02f, u * 0.02f, fill)

        // Cinemática directa
        val q1 = (-PI / 2 + 0.6 * sin(t * 0.9)).toFloat()
        val q2 = (0.9 + 0.7 * sin(t * 1.3 + 1.0)).toFloat()
        val x1 = bx + l1 * cos(q1)
        val y1 = by + l1 * sin(q1)
        val x2 = x1 + l2 * cos(q1 + q2)
        val y2 = y1 + l2 * sin(q1 + q2)

        // Traza del efector final
        trail.addLast(floatArrayOf(x2, y2))
        while (trail.size > 90) trail.removeFirst()
        var i = 0
        var prev: FloatArray? = null
        stroke.strokeWidth = u * 0.008f
        for (p in trail) {
            prev?.let {
                stroke.color = alpha(cyan, (200f * i / trail.size).toInt())
                c.drawLine(it[0], it[1], p[0], p[1], stroke)
            }
            prev = p
            i++
        }

        // Eslabones
        stroke.color = accent
        stroke.strokeWidth = u * 0.055f
        c.drawLine(bx, by, x1, y1, stroke)
        stroke.strokeWidth = u * 0.042f
        c.drawLine(x1, y1, x2, y2, stroke)

        // Articulaciones
        stroke.color = cyan
        stroke.strokeWidth = u * 0.008f
        fill.color = ContextCompat.getColor(context, R.color.bg_base)
        for ((x, y, r) in listOf(Triple(bx, by, 0.045f), Triple(x1, y1, 0.035f))) {
            c.drawCircle(x, y, u * r, fill)
            c.drawCircle(x, y, u * r, stroke)
        }

        // Pinza
        val a = q1 + q2
        val open = (0.35 + 0.25 * sin(t * 2.0)).toFloat()
        val g = u * 0.07f
        stroke.color = white
        stroke.strokeWidth = u * 0.014f
        c.drawLine(x2, y2, x2 + g * cos(a + open), y2 + g * sin(a + open), stroke)
        c.drawLine(x2, y2, x2 + g * cos(a - open), y2 + g * sin(a - open), stroke)
    }

    // ---------- Red neuronal ----------

    private val layers = intArrayOf(3, 5, 5, 2)

    private fun nodePos(layer: Int, idx: Int): FloatArray {
        val n = layers[layer]
        val x = width * (0.15f + 0.7f * layer / (layers.size - 1))
        val span = height * 0.7f
        val y = height / 2f + (idx - (n - 1) / 2f) * (span / 5f)
        return floatArrayOf(x, y)
    }

    private fun drawNeural(c: Canvas, t: Float) {
        val u = s
        stroke.strokeWidth = u * 0.004f
        var e = 0
        for (l in 0 until layers.size - 1) {
            for (i in 0 until layers[l]) for (j in 0 until layers[l + 1]) {
                val a = nodePos(l, i)
                val b = nodePos(l + 1, j)
                stroke.color = alpha(dim, 45)
                c.drawLine(a[0], a[1], b[0], b[1], stroke)
                // Pulso: cada conexión tiene su fase; el frente avanza capa por capa
                val phase = frac(t * 0.55f + hash(e) * 0.8f - l * 0.33f)
                if (phase < 0.6f) {
                    val k = phase / 0.6f
                    fill.color = alpha(cyan, (255 * (1f - k * 0.5f)).toInt())
                    c.drawCircle(lerp(a[0], b[0], k), lerp(a[1], b[1], k), u * 0.011f, fill)
                }
                e++
            }
        }
        for (l in layers.indices) for (i in 0 until layers[l]) {
            val p = nodePos(l, i)
            val glow = 0.5f + 0.5f * sin(t * 2.2f + l * 1.3f + i)
            fill.color = alpha(cyan, (40 + 60 * glow).toInt())
            c.drawCircle(p[0], p[1], u * 0.05f, fill)
            fill.color = ContextCompat.getColor(context, R.color.bg_surface)
            c.drawCircle(p[0], p[1], u * 0.032f, fill)
            stroke.color = if (l == layers.size - 1) green else cyan
            stroke.strokeWidth = u * 0.007f
            c.drawCircle(p[0], p[1], u * 0.032f, stroke)
        }
    }

    // ---------- Placa de circuito ----------

    private fun drawPcb(c: Canvas, t: Float) {
        val u = s
        val cx = width / 2f
        val cy = height / 2f
        val half = u * 0.14f

        // Pistas: desde los pines del chip hacia pads en el borde, con un codo a 90°
        val traces = ArrayList<FloatArray>()
        for (k in 0 until 4) {
            val off = (k - 1.5f) * half * 0.5f
            traces += floatArrayOf(cx - half, cy + off, cx - half - u * 0.12f, cy + off, width * 0.08f, cy + off * 2.2f)
            traces += floatArrayOf(cx + half, cy + off, cx + half + u * 0.12f, cy + off, width * 0.92f, cy + off * 2.2f)
            traces += floatArrayOf(cx + off, cy - half, cx + off, cy - half - u * 0.08f, cx + off * 2.6f, height * 0.08f)
            traces += floatArrayOf(cx + off, cy + half, cx + off, cy + half + u * 0.08f, cx + off * 2.6f, height * 0.92f)
        }
        stroke.strokeWidth = u * 0.008f
        traces.forEachIndexed { idx, tr ->
            stroke.color = alpha(green, 110)
            path.reset()
            path.moveTo(tr[0], tr[1])
            path.lineTo(tr[2], tr[3])
            path.lineTo(tr[4], tr[5])
            c.drawPath(path, stroke)
            fill.color = alpha(green, 160)
            c.drawCircle(tr[4], tr[5], u * 0.018f, fill)

            // Señal viajando (ida hacia el pad)
            val k = frac(t * 0.45f + hash(idx))
            val l1 = dist(tr[0], tr[1], tr[2], tr[3])
            val l2 = dist(tr[2], tr[3], tr[4], tr[5])
            val d = k * (l1 + l2)
            val (x, y) = if (d < l1) {
                val f = d / l1
                lerp(tr[0], tr[2], f) to lerp(tr[1], tr[3], f)
            } else {
                val f = (d - l1) / l2
                lerp(tr[2], tr[4], f) to lerp(tr[3], tr[5], f)
            }
            fill.color = if (idx % 3 == 0) cyan else white
            c.drawCircle(x, y, u * 0.012f, fill)
        }

        // Chip
        rect.set(cx - half, cy - half, cx + half, cy + half)
        fill.color = ContextCompat.getColor(context, R.color.bg_surface)
        c.drawRoundRect(rect, u * 0.02f, u * 0.02f, fill)
        stroke.color = green
        stroke.strokeWidth = u * 0.008f
        c.drawRoundRect(rect, u * 0.02f, u * 0.02f, stroke)
        val pulse = 0.5f + 0.5f * sin(t * 3f)
        fill.color = alpha(green, (80 + 120 * pulse).toInt())
        c.drawCircle(cx - half * 0.6f, cy - half * 0.6f, u * 0.015f, fill)
        stroke.color = alpha(white, 140)
        stroke.strokeWidth = u * 0.005f
        rect.inset(half * 0.35f, half * 0.35f)
        c.drawRect(rect, stroke)
    }

    // ---------- Órbitas (carreras) ----------

    private fun drawOrbits(c: Canvas, t: Float) {
        val u = s
        val cx = width / 2f
        val cy = height / 2f
        val colors = intArrayOf(accent, cyan, green)
        for (k in 0 until 3) {
            val r = u * (0.18f + 0.1f * k)
            stroke.color = alpha(dim, 60)
            stroke.strokeWidth = u * 0.004f
            c.drawCircle(cx, cy, r, stroke)
            val a = t * (0.6f - 0.15f * k) + k * 2.1f
            fill.color = colors[k]
            c.drawCircle(cx + r * cos(a), cy + r * sin(a), u * 0.03f, fill)
            fill.color = alpha(colors[k], 70)
            c.drawCircle(cx + r * cos(a), cy + r * sin(a), u * 0.05f, fill)
        }
        fill.color = accent
        c.drawCircle(cx, cy, u * 0.09f, fill)
        stroke.color = white
        stroke.strokeWidth = u * 0.01f
        c.drawCircle(cx, cy, u * 0.09f, stroke)
    }

    // ---------- Cadena de vinculación ----------

    private fun drawChain(c: Canvas, t: Float) {
        val u = s
        val y = height / 2f
        val xs = floatArrayOf(width * 0.18f, width * 0.5f, width * 0.82f)
        val colors = intArrayOf(cyan, accent, green)
        stroke.strokeWidth = u * 0.01f
        for (k in 0 until 2) {
            stroke.color = alpha(dim, 90)
            c.drawLine(xs[k], y, xs[k + 1], y, stroke)
            val f = frac(t * 0.5f + k * 0.5f)
            fill.color = cyan
            c.drawCircle(lerp(xs[k], xs[k + 1], f), y, u * 0.016f, fill)
        }
        for (k in 0 until 3) {
            val grow = 1f + 0.08f * sin(t * 2f + k * 1.4f)
            fill.color = alpha(colors[k], 50)
            c.drawCircle(xs[k], y, u * 0.12f * grow, fill)
            fill.color = ContextCompat.getColor(context, R.color.bg_surface)
            c.drawCircle(xs[k], y, u * 0.08f, fill)
            stroke.color = colors[k]
            stroke.strokeWidth = u * 0.01f
            c.drawCircle(xs[k], y, u * 0.08f, stroke)
        }
    }

    // ---------- utilidades ----------

    private fun alpha(color: Int, a: Int) = ColorUtils.setAlphaComponent(color, a.coerceIn(0, 255))
    private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f
    private fun frac(x: Float) = x - kotlin.math.floor(x)
    private fun hash(i: Int): Float = frac(sin(i * 12.9898f) * 43758.547f)
    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float) =
        kotlin.math.hypot(x2 - x1, y2 - y1)
}
