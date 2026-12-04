package io.github.marks_jhojan.cicerone.assistant

import io.github.marks_jhojan.cicerone.content.Content

/**
 * Corrige errores repetidos del dictado de Vosk (modelo small-es-0.42) antes de clasificar.
 *
 * El modelo pequeño no tiene en su vocabulario muchas marcas y nombres propios, y confunde algunas
 * frases. Las correcciones vienen del paquete de contenido (`speech_fixes.json`) porque dependen del
 * vocabulario de cada lugar; cada caso nuevo sale del log (`adb logcat -s CiceroneVoice`). Se aplica
 * sobre la pregunta en minúsculas; el texto que ve el visitante en pantalla no cambia.
 */
object SpeechFixes {

    fun apply(text: String, fixes: List<Pair<Regex, String>> = Content.pack?.speechFixes.orEmpty()): String {
        var t = text.lowercase()
        for ((re, to) in fixes) t = re.replace(t, to)
        return t
    }
}
