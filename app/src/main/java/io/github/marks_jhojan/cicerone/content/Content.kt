package io.github.marks_jhojan.cicerone.content

import io.github.marks_jhojan.cicerone.pack.Pack
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.pack.Spoken

/**
 * Paquete de contenido activo. Lo fija [io.github.marks_jhojan.cicerone.pack.PackRepository] al
 * arrancar; el resto de la app lo lee de aquí. Si el paquete no cargó, [pack] es null y [status]
 * explica por qué (Diagnósticos lo muestra; el asistente responde que no tiene contenido).
 */
object Content {
    @Volatile var pack: Pack? = null
        private set
    @Volatile var status: PackResult? = null
        private set

    fun set(result: PackResult) {
        status = result
        pack = (result as? PackResult.Ok)?.pack
    }

    /** Línea del guion ([io.github.marks_jhojan.cicerone.pack.Dialogues] OPEN_EXPLORER, CHAT_THINKING…). */
    fun line(id: String): Spoken = pack?.dialogues?.line(id) ?: Spoken("")

    fun randomGreeting(): String = pack?.dialogues?.greetings?.randomOrNull().orEmpty()

    val greetingTilt: Int get() = pack?.dialogues?.greetingTilt ?: 25
    val standbyTilt: Int get() = pack?.dialogues?.standbyTilt ?: 0
}
