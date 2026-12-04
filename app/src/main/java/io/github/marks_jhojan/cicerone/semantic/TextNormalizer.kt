package io.github.marks_jhojan.cicerone.semantic

import java.text.Normalizer

/**
 * Limpieza de la pregunta antes de convertirla en vector.
 *
 * Debe dar EXACTAMENTE lo mismo que `normalize()` de tools/semantic_common.py, porque los ejemplos del
 * JSON se calibran en Python y se indexan aquí. A diferencia de LocalBrain.normalize, conserva las
 * tildes y la ñ: el modelo las conoce y le ayudan a distinguir palabras.
 */
object TextNormalizer {

    /** Sube este número si cambia la normalización: invalida la caché de vectores del robot. */
    const val VERSION = 1

    // Clases Unicode explícitas: Android usa el motor ICU, que NO admite el modificador (?U) de Java
    // (lanza PatternSyntaxException; 10 nov). \p{L} letras, \p{N} números, \s + \p{Z} espacios de
    // cualquier tipo: así coincide con \w y \s de Python en Android y en la JVM de las pruebas.
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}\\s\\p{Z}]|_")
    private val WAKE = Regex("\\bhola[\\s\\p{Z}]+robot\\b")
    private val SPACES = Regex("[\\s\\p{Z}]+")

    fun normalize(text: String): String {
        var s = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()
        s = NOT_WORD.replace(s, " ")
        s = WAKE.replace(s, " ")
        return SPACES.replace(s, " ").trim()
    }
}
