package io.github.marks_jhojan.cicerone.assistant

/** Una línea de la conversación. Vive en MainActivity para sobrevivir a la navegación. */
data class ChatLine(
    val text: String,
    val fromUser: Boolean,
    val action: LocalBrain.Action? = null,
    /** Mensaje del sistema (errores, avisos): se muestra atenuado. */
    val muted: Boolean = false,
)
