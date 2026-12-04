package io.github.marks_jhojan.cicerone.pack

/**
 * Paquete de contenido: todo lo que Cicerone sabe de un lugar concreto (un museo, un laboratorio,
 * una recepción). El motor (voz, búsqueda semántica, reglas, UI) no conoce ningún lugar; lo lee de
 * aquí. Se carga desde `assets/packs/<id>/` con [PackParser] y se combina con el paquete base `core`.
 *
 * Todo lo que el robot dice tiene dos formas ([Spoken]): la de pantalla y la que lee el TTS, que en
 * español pronuncia mal siglas, correos, cifras y marcas.
 */
data class Pack(
    val meta: PackMeta,
    val facts: Map<String, Fact>,
    val dialogues: Dialogues,
    val topics: List<Topic>,
    val map: SiteMap?,
    /** JSON crudo de las preguntas frecuentes (lo indexa semantic/FaqBase). */
    val faqJson: String?,
    /** JSON crudo de las intenciones del clasificador (lo indexa semantic/KnowledgeBase). */
    val intentsJson: String?,
    /** Correcciones del dictado de Vosk (expresión regular → reemplazo), del paquete y de `core`. */
    val speechFixes: List<Pair<Regex, String>>,
) {
    fun topic(id: String?): Topic? = topics.firstOrNull { it.id == id }

    /** Todas las frases fijas del paquete, para pre-sintetizarlas (caché de voz). */
    val allSpeech: List<String>
        get() = buildList {
            add(dialogues.voiceTest.speech)
            addAll(dialogues.greetings)
            dialogues.lines.values.forEach { add(it.speech) }
            facts.values.forEach { add(it.spoken.speech) }
            topics.forEach { add(it.spoken.speech) }
            map?.destinations?.forEach { add(it.spoken.speech) }
        }.distinct()
}

/** Texto de pantalla, texto hablado e inclinación de la cabeza de Temi (grados, -25…55). */
data class Spoken(val text: String, val speech: String = text, val tilt: Int = 0)

data class PackMeta(
    val id: String,
    val version: String,
    val name: String,
    val shortName: String,
    val persona: Persona,
    val place: Place,
    val hours: List<OpenSlot>,
    val accent: Accent,
    /** Palabras con las que un visitante nombra el lugar («museo», «aurora»). */
    val placeKeys: List<String>,
    /** Archivo de logo dentro de la carpeta del paquete, o null para mostrar el nombre en texto. */
    val logo: String?,
    /** Preguntas sugeridas en la pantalla del asistente. */
    val suggestions: List<String>,
)

data class Persona(val name: String, val creator: String, val language: String)

data class Place(
    val city: String,
    val latitude: Double,
    val longitude: Double,
    /** Zona horaria IANA del lugar: «¿está abierto?» la usa aunque el robot tenga otra. */
    val timeZone: String,
    /** Respuesta cuando no hay datos del clima (sin internet). */
    val typicalWeather: Spoken?,
)

/**
 * Franja de atención. [days] usa las constantes de java.util.Calendar (DOMINGO = 1 … SÁBADO = 7);
 * las horas van en minutos desde la medianoche. (Sin java.time: el Temi tiene minSdk 23.)
 */
data class OpenSlot(val days: Set<Int>, val openMinute: Int, val closeMinute: Int)

data class Fact(val id: String, val spoken: Spoken, val keys: List<String>)

data class Dialogues(
    val greetings: List<String>,
    val greetingTilt: Int,
    val answerTilt: Int,
    val standbyTilt: Int,
    val lines: Map<String, Spoken>,
) {
    val voiceTest: Spoken get() = line(VOICE_TEST)

    fun line(id: String): Spoken = lines[id] ?: Spoken(id)

    companion object {
        const val OPEN_EXPLORER = "abrir_explorador"
        const val OPEN_DIRECTIONS = "abrir_direcciones"
        const val OPEN_CHAT = "abrir_chat"
        const val CHAT_NO_SERVER = "chat_sin_servidor"
        const val CHAT_THINKING = "chat_pensando"
        const val CHAT_ERROR = "chat_error"
        const val VOICE_TEST = "prueba_voz"
        val REQUIRED = listOf(OPEN_EXPLORER, OPEN_DIRECTIONS, OPEN_CHAT, CHAT_NO_SERVER, CHAT_THINKING, CHAT_ERROR, VOICE_TEST)
    }
}

data class Topic(
    val id: String,
    val group: Group,
    val kicker: String,
    val title: String,
    val summary: String,
    val sections: List<Section>,
    val spoken: Spoken,
    val anim: Anim,
    val accent: Accent,
    val icon: Icon,
    val meta: String,
    val keys: List<String>,
) {
    data class Section(val heading: String, val items: List<String>)

    /** AREA: tarjetas grandes del Explorador; EXTRA: filas debajo. */
    enum class Group(val json: String) { AREA("area"), EXTRA("extra") }
}

/** Coordenadas normalizadas del croquis: (0,0) arriba a la izquierda, (1,1) abajo a la derecha. */
data class P(val x: Float, val y: Float)

data class SiteMap(
    /** Ancho / alto del plano. */
    val aspect: Float,
    val outline: List<P>,
    /** Hueco de la puerta en la pared inferior (x izquierda, x derecha). */
    val door: Pair<Float, Float>,
    val robot: P,
    val dock: P?,
    /** Zona donde está el robot: «¿dónde estoy?» responde con su ruta. */
    val robotZone: String,
    val zones: List<Zone>,
    val destinations: List<Destination>,
) {
    data class Zone(
        val id: String,
        val label: String,
        val left: Float, val top: Float, val right: Float, val bottom: Float,
        val accent: Accent,
        /** false = pasillo o zona de paso: se dibuja, pero no es un destino. */
        val isDestination: Boolean,
        val keys: List<String>,
    ) {
        val center get() = P((left + right) / 2f, (top + bottom) / 2f)
    }

    data class Destination(
        val zoneId: String,
        val title: String,
        val subtitle: String,
        val route: List<P>,
        val steps: List<String>,
        val spoken: Spoken,
    )

    fun zone(id: String?): Zone? = zones.firstOrNull { it.id == id }
    fun destination(zoneId: String?): Destination? = destinations.firstOrNull { it.zoneId == zoneId }
}

/** Colores de acento disponibles para un paquete (la UI los traduce a recursos de color). */
enum class Accent(val json: String) { CYAN("cian"), GREEN("verde"), PRIMARY("primario"), RUBY("rubi"), NEUTRAL("neutro") }

/** Animaciones de la cabecera de un tema (las dibuja ui/view/AreaAnimationView). */
enum class Anim(val json: String) {
    ROBOT_ARM("brazo"), NEURAL_NET("red_neuronal"), CIRCUIT("circuito"), ORBITS("orbitas"), CHAIN("cadena")
}

/** Íconos disponibles para los temas (la UI los traduce a drawables). */
enum class Icon(val json: String) {
    ROBOT("robot"), BRAIN("cerebro"), CHIP("chip"), SCHOOL("escuela"), HANDSHAKE("manos"), MAP("mapa"), CHAT("chat")
}
