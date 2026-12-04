package io.github.marks_jhojan.cicerone.ui.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.pack.SiteMap
import io.github.marks_jhojan.cicerone.ui.color
import kotlin.math.min
import kotlin.math.sin

/**
 * Croquis interactivo del paquete de contenido. Dibuja las zonas de [siteMap], la posición del robot,
 * la base de carga y, para el destino elegido, la ruta animada. Las zonas que no son destino
 * (pasillos) van punteadas. Tocar una zona equivale a elegirla en la lista.
 */
class SiteMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onZoneTapped: ((String) -> Unit)? = null

    /** Croquis a dibujar; null = el paquete no trae croquis (no se dibuja nada). */
    var siteMap: SiteMap? = null
        set(value) {
            field = value
            rebuildOutline()
            invalidate()
        }

    var selected: SiteMap.Destination? = null
        set(value) {
            field = value
            routeStart = SystemClock.uptimeMillis()
            invalidate()
        }

    private val plan = RectF()
    private val tmp = RectF()
    private val route = Path()
    private val outline = Path()
    private val seg = Path()
    private val measure = PathMeasure()
    private val pos = FloatArray(2)
    private var routeStart = SystemClock.uptimeMillis()

    private val cyan = ContextCompat.getColor(context, R.color.accent_cyan)
    private val dim = ContextCompat.getColor(context, R.color.text_secondary)
    private val white = ContextCompat.getColor(context, R.color.text_primary)
    private val surface = ContextCompat.getColor(context, R.color.bg_surface)
    private val green = ContextCompat.getColor(context, R.color.accent_green)
    private val bolt = Path()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = white
        textAlign = Paint.Align.CENTER
        typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_sans_medium) ?: Typeface.DEFAULT
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Plano con la proporción del croquis, centrado; abajo queda espacio para "ESTÁS AQUÍ"
        val pad = min(w, h) * 0.03f
        val bottomExtra = h * 0.07f
        val aw = w - 2 * pad
        val ah = h - 2 * pad - bottomExtra
        val ratio = siteMap?.aspect ?: 1.5f
        val pw: Float
        val ph: Float
        if (aw / ah > ratio) { ph = ah; pw = ah * ratio } else { pw = aw; ph = aw / ratio }
        val l = (w - pw) / 2f
        val t = pad + (ah - ph) / 2f
        plan.set(l, t, l + pw, t + ph)
        rebuildOutline()
    }

    private fun rebuildOutline() {
        outline.reset()
        val map = siteMap ?: return
        if (plan.isEmpty) return
        map.outline.forEachIndexed { i, p ->
            if (i == 0) outline.moveTo(px(p.x), py(p.y)) else outline.lineTo(px(p.x), py(p.y))
        }
        outline.close()
    }

    private fun px(x: Float) = plan.left + x * plan.width()
    private fun py(y: Float) = plan.top + y * plan.height()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val map = siteMap ?: return
        if (plan.isEmpty) return
        val u = plan.width()
        val now = SystemClock.uptimeMillis()

        // Contorno del lugar
        fill.color = ColorUtils.setAlphaComponent(surface, 150)
        canvas.drawPath(outline, fill)
        stroke.color = ColorUtils.setAlphaComponent(dim, 140)
        stroke.strokeWidth = u * 0.003f
        stroke.pathEffect = null
        canvas.drawPath(outline, stroke)

        // Puerta de entrada: hueco en la pared inferior, marcado en cian
        fill.color = surface
        val (doorLeft, doorRight) = map.door
        canvas.drawRect(px(doorLeft), plan.bottom - u * 0.004f, px(doorRight), plan.bottom + u * 0.004f, fill)
        stroke.color = cyan
        stroke.strokeWidth = u * 0.006f
        canvas.drawLine(px(doorLeft), plan.bottom, px(doorLeft) + u * 0.012f, plan.bottom, stroke)
        canvas.drawLine(px(doorRight) - u * 0.012f, plan.bottom, px(doorRight), plan.bottom, stroke)

        // Zonas
        val sel = selected?.zoneId
        text.textSize = u * 0.03f
        for (z in map.zones) {
            val c = ContextCompat.getColor(context, z.accent.color)
            val active = z.id == sel
            tmp.set(px(z.left), py(z.top), px(z.right), py(z.bottom))
            fill.color = ColorUtils.setAlphaComponent(c, if (active) 70 else if (z.isDestination) 28 else 16)
            canvas.drawRoundRect(tmp, u * 0.01f, u * 0.01f, fill)
            stroke.color = ColorUtils.setAlphaComponent(c, if (active) 255 else 110)
            stroke.strokeWidth = u * if (active) 0.005f else 0.0025f
            stroke.pathEffect = if (z.isDestination) null else DashPathEffect(floatArrayOf(u * 0.01f, u * 0.008f), 0f)
            canvas.drawRoundRect(tmp, u * 0.01f, u * 0.01f, stroke)
            text.color = if (active) white else ColorUtils.setAlphaComponent(white, 190)
            drawLabel(canvas, z.label, tmp)
        }
        stroke.pathEffect = null

        // Ruta animada
        selected?.takeIf { it.route.size > 1 }?.let { d ->
            route.reset()
            route.moveTo(px(d.route[0].x), py(d.route[0].y))
            for (p in d.route.drop(1)) route.lineTo(px(p.x), py(p.y))
            measure.setPath(route, false)
            val len = measure.length
            val grow = ((now - routeStart) / 900f).coerceAtMost(1f)

            seg.reset()
            measure.getSegment(0f, len * grow, seg, true)
            stroke.color = cyan
            stroke.strokeWidth = u * 0.008f
            stroke.pathEffect = DashPathEffect(floatArrayOf(u * 0.018f, u * 0.012f), -(now % 1000) / 1000f * u * 0.06f)
            canvas.drawPath(seg, stroke)
            stroke.pathEffect = null

            // Punto que recorre la ruta y flecha en el destino
            if (grow >= 1f) {
                val f = ((now - routeStart) % 2600) / 2600f
                measure.getPosTan(len * f, pos, null)
                fill.color = white
                canvas.drawCircle(pos[0], pos[1], u * 0.008f, fill)
            }
            val end = d.route.last()
            fill.color = cyan
            canvas.drawCircle(px(end.x), py(end.y), u * 0.012f, fill)
        }

        // Base de carga del robot (opcional)
        map.dock?.let { drawDock(canvas, px(it.x), py(it.y), u) }

        // Robot: "Estás aquí"
        val pulse = 0.5f + 0.5f * sin(now / 300f)
        val tx = px(map.robot.x)
        val ty = py(map.robot.y)
        fill.color = ColorUtils.setAlphaComponent(cyan, (60 + 80 * pulse).toInt())
        canvas.drawCircle(tx, ty, u * (0.02f + 0.008f * pulse), fill)
        fill.color = cyan
        canvas.drawCircle(tx, ty, u * 0.011f, fill)
        text.color = cyan
        text.textSize = u * 0.02f
        val here = map.zone(map.robotZone)?.label?.let { "ESTÁS AQUÍ · ${it.uppercase()}" } ?: "ESTÁS AQUÍ"
        canvas.drawText(here, tx, plan.bottom + u * 0.035f, text)

        postInvalidateOnAnimation()
    }

    private fun drawDock(canvas: Canvas, cx: Float, cy: Float, u: Float) {
        fill.color = ColorUtils.setAlphaComponent(green, 60)
        canvas.drawCircle(cx, cy, u * 0.014f, fill)
        stroke.color = green
        stroke.strokeWidth = u * 0.0025f
        canvas.drawCircle(cx, cy, u * 0.014f, stroke)
        drawBolt(canvas, cx, cy, u * 0.009f)
        text.color = ColorUtils.setAlphaComponent(green, 230)
        text.textSize = u * 0.018f
        canvas.drawText("Base de carga", cx, cy + u * 0.036f, text)
    }

    /** Rayo de la base de carga. */
    private fun drawBolt(canvas: Canvas, x: Float, y: Float, r: Float) {
        bolt.reset()
        bolt.moveTo(x + r * 0.15f, y - r)
        bolt.lineTo(x - r * 0.55f, y + r * 0.15f)
        bolt.lineTo(x - r * 0.05f, y + r * 0.15f)
        bolt.lineTo(x - r * 0.2f, y + r)
        bolt.lineTo(x + r * 0.55f, y - r * 0.2f)
        bolt.lineTo(x + r * 0.05f, y - r * 0.2f)
        bolt.close()
        fill.color = green
        canvas.drawPath(bolt, fill)
    }

    /** Etiqueta centrada en la zona; parte en dos líneas si no cabe. */
    private fun drawLabel(canvas: Canvas, label: String, r: RectF) {
        val maxW = r.width() * 0.9f
        val lines = if (text.measureText(label) <= maxW) listOf(label) else {
            val words = label.split(" ")
            val mid = words.size / 2
            listOf(words.take(mid).joinToString(" "), words.drop(mid).joinToString(" "))
        }
        val lh = text.textSize * 1.2f
        var y = r.centerY() - (lines.size - 1) * lh / 2f + text.textSize * 0.35f
        for (l in lines) {
            canvas.drawText(l, r.centerX(), y, text)
            y += lh
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val x = (event.x - plan.left) / plan.width()
                val y = (event.y - plan.top) / plan.height()
                siteMap?.zones?.firstOrNull { z ->
                    z.isDestination && x in z.left..z.right && y in z.top..z.bottom
                }?.let { onZoneTapped?.invoke(it.id) }
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
