package io.github.marks_jhojan.cicerone.content

/**
 * Todas las frases fijas que el robot puede decir. Se pre-sintetizan a audio al iniciar la app
 * (AndroidTts.precache) para que suenen al instante y sin cortes en el procesador del robot.
 * Las respuestas del servidor de IA no están aquí: se sintetizan en vivo.
 */
object Script {
    val FIXED_LINES: List<String>
        get() = Content.pack?.allSpeech.orEmpty()
}
