package io.github.marks_jhojan.cicerone.ui

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.textfield.TextInputLayout
import io.github.marks_jhojan.cicerone.content.Content

/**
 * Textos de la interfaz con datos del paquete: los strings.xml usan `{robot}`, `{lugar}` y
 * `{lugar_corto}`, y aquí se reemplazan por los del paquete activo. Así la app no tiene ningún
 * nombre de lugar escrito en el código ni en los recursos.
 */
object PackText {

    fun fill(text: String): String {
        if ('{' !in text) return text
        val m = Content.pack?.meta
        return text
            .replace("{robot}", m?.persona?.name ?: "Cicerone")
            .replace("{lugar_corto}", m?.shortName ?: "este lugar")
            .replace("{lugar}", m?.name ?: "este lugar")
    }

    /** Recorre la vista y rellena textos y pistas que tengan marcadores. */
    fun apply(view: View) {
        when (view) {
            is TextInputLayout -> view.hint?.toString()?.let { if ('{' in it) view.hint = fill(it) }
            is TextView -> {
                view.text?.toString()?.let { if ('{' in it) view.text = fill(it) }
                view.hint?.toString()?.let { if ('{' in it) view.hint = fill(it) }
                view.contentDescription?.toString()?.let { if ('{' in it) view.contentDescription = fill(it) }
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) apply(view.getChildAt(i))
    }
}
