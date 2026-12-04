package io.github.marks_jhojan.cicerone.core

import android.os.Handler
import android.os.Looper

/**
 * Vuelve a reposo tras [timeoutMs] sin toques. Se reinicia con cada toque y se pausa
 * mientras Temi habla o espera al servidor (fallo de un temporizador ingenuo que no se pausa).
 */
class IdleTimer(
    private val timeoutMs: Long,
    private val onTimeout: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var paused = false
    private val task = Runnable {
        if (running && !paused) {
            running = false
            onTimeout()
        }
    }

    val isRunning: Boolean get() = running

    fun start() {
        running = true
        reschedule()
    }

    fun stop() {
        running = false
        handler.removeCallbacks(task)
    }

    fun kick() {
        if (running) reschedule()
    }

    fun setPaused(value: Boolean) {
        paused = value
        if (value) handler.removeCallbacks(task) else kick()
    }

    private fun reschedule() {
        handler.removeCallbacks(task)
        if (!paused) handler.postDelayed(task, timeoutMs)
    }
}
