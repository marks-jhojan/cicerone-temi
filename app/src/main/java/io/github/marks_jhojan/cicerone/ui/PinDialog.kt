package io.github.marks_jhojan.cicerone.ui

import android.app.Activity
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.button.MaterialButton
import io.github.marks_jhojan.cicerone.R
import io.github.marks_jhojan.cicerone.config.ConfigManager

/**
 * PIN técnico con teclado numérico propio: no depende del teclado del sistema del Temi
 * y solo usa toques cortos. 5 errores seguidos bloquean 30 s.
 */
class PinDialog(
    private val activity: Activity,
    private val config: ConfigManager,
    private val onGranted: () -> Unit,
) {

    fun show() {
        val now = SystemClock.elapsedRealtime()
        if (now < lockedUntil) {
            val s = (lockedUntil - now) / 1000 + 1
            android.widget.Toast.makeText(activity, "Bloqueado. Intenta en $s s", android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        val res = activity.resources
        val gap = res.getDimensionPixelSize(R.dimen.gap_m)
        val keySize = res.getDimensionPixelSize(R.dimen.btn_h)
        val entered = StringBuilder()

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(gap * 2, gap * 2, gap * 2, gap)
        }
        val title = TextView(activity).apply {
            text = "Acceso técnico"
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_card_title))
            typeface = ResourcesCompat.getFont(activity, R.font.chakra_petch_bold)
        }
        val hint = TextView(activity).apply {
            text = "Solo personal autorizado"
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_body_s))
            setPadding(0, gap / 2, 0, gap)
        }
        val dots = TextView(activity).apply {
            text = "—"
            letterSpacing = 0.4f
            setTextColor(ContextCompat.getColor(activity, R.color.accent_cyan))
            setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_title))
            setPadding(0, 0, 0, gap)
        }
        root.addView(title)
        root.addView(hint)
        root.addView(dots)

        lateinit var dialog: AlertDialog

        fun render() {
            dots.text = if (entered.isEmpty()) "—" else "●".repeat(entered.length)
        }

        fun submit() {
            if (config.checkPin(entered.toString())) {
                failures = 0
                dialog.dismiss()
                onGranted()
            } else {
                failures++
                entered.clear()
                render()
                if (failures >= MAX_FAILURES) {
                    failures = 0
                    lockedUntil = SystemClock.elapsedRealtime() + LOCK_MS
                    dialog.dismiss()
                    android.widget.Toast.makeText(activity, "Demasiados intentos. Espera 30 s", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    hint.text = "PIN incorrecto · intento $failures de $MAX_FAILURES"
                    hint.setTextColor(ContextCompat.getColor(activity, R.color.ruby))
                    dots.animate().translationX(gap.toFloat()).setDuration(60).withEndAction {
                        dots.animate().translationX(0f).setDuration(60).start()
                    }.start()
                }
            }
        }

        val grid = GridLayout(activity).apply {
            columnCount = 3
            rowCount = 4
        }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK")
        keys.forEach { k ->
            val btn = MaterialButton(activity).apply {
                text = k
                setAllCaps(false)
                insetTop = 0
                insetBottom = 0
                minWidth = 0
                minimumWidth = 0
                setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.text_card_title) * 0.8f)
                typeface = ResourcesCompat.getFont(activity, R.font.chakra_petch_semibold)
                cornerRadius = res.getDimensionPixelSize(R.dimen.btn_radius)
                backgroundTintList = ContextCompat.getColorStateList(
                    activity, if (k == "OK") R.color.brand_primary else R.color.bg_surface
                )
                setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
                setOnClickListener {
                    when (k) {
                        "⌫" -> if (entered.isNotEmpty()) entered.deleteCharAt(entered.length - 1)
                        "OK" -> { submit(); return@setOnClickListener }
                        else -> if (entered.length < 8) entered.append(k)
                    }
                    render()
                }
            }
            val lp = GridLayout.LayoutParams().apply {
                width = (keySize * 1.6f).toInt()
                height = keySize
                setMargins(gap / 2, gap / 2, gap / 2, gap / 2)
            }
            grid.addView(btn, lp)
        }
        root.addView(grid)

        dialog = AlertDialog.Builder(activity)
            .setView(root)
            .setNegativeButton("Cancelar", null)
            .create()
        showImmersive(activity, dialog)
    }

    companion object {
        private const val MAX_FAILURES = 5
        private const val LOCK_MS = 30_000L
        private var failures = 0
        private var lockedUntil = 0L

        /**
         * Muestra el diálogo sin sacar las barras del sistema: se abre sin foco,
         * copia las banderas de pantalla completa de la Activity y luego recupera el foco.
         */
        fun showImmersive(activity: Activity, dialog: AlertDialog) {
            val w = dialog.window
            w?.setFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            )
            dialog.show()
            if (w != null) {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility
                w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                w.setBackgroundDrawableResource(R.drawable.bg_dialog)
            }
        }
    }
}
