package io.github.marks_jhojan.cicerone.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.Toast

/**
 * Entrada oculta al modo técnico sobre el logo.
 *
 * En el Temi la pulsación larga no llegó a dispararse (prueba del 20 oct), así que la vía
 * principal es una secuencia de toques cortos: [taps] toques en menos de [windowMs].
 * Se cuenta en ACTION_DOWN (no en UP/click) para que un ACTION_CANCEL — p. ej. si el
 * cabezal cede al presionarlo y el dedo se desliza — no anule el toque.
 *
 * La pulsación de [holdMs] se mantiene como vía secundaria por si funciona en otro equipo.
 */
object AdminGesture {

    @SuppressLint("ClickableViewAccessibility")
    fun attach(
        target: View,
        taps: Int = 5,
        windowMs: Long = 3_000L,
        holdMs: Long = 3_000L,
        onTrigger: () -> Unit,
    ) {
        val handler = Handler(Looper.getMainLooper())
        val stamps = ArrayDeque<Long>()
        var hint: Toast? = null

        fun fire() {
            stamps.clear()
            hint?.cancel()
            target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onTrigger()
        }

        val holdFire = Runnable { fire() }

        target.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val now = SystemClock.uptimeMillis()
                    stamps.addLast(now)
                    while (stamps.isNotEmpty() && now - stamps.first() > windowMs) stamps.removeFirst()
                    val remaining = taps - stamps.size
                    if (remaining <= 0) {
                        handler.removeCallbacks(holdFire)
                        fire()
                    } else {
                        handler.postDelayed(holdFire, holdMs)
                        if (remaining <= 2) {
                            hint?.cancel()
                            hint = Toast.makeText(
                                target.context,
                                if (remaining == 1) "1 toque más para el modo técnico"
                                else "$remaining toques más para el modo técnico",
                                Toast.LENGTH_SHORT
                            ).also { it.show() }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(holdFire)
            }
            true
        }
    }
}
