package io.github.marks_jhojan.cicerone.semantic

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import io.github.marks_jhojan.cicerone.assistant.LocalBrain

/**
 * Base de conocimiento del asistente semántico (`intents.json` del paquete de contenido).
 *
 * Cada intención tiene ejemplos (cómo podría preguntarse) y una acción. Las acciones «ruta», «tema» y
 * «dato» reutilizan el resto del paquete (croquis, temas, datos), así el croquis, el Explorador y
 * el asistente nunca dicen cosas distintas. Solo «texto» trae su propia respuesta en el JSON.
 */
class KnowledgeBase private constructor(
    val version: String,
    val tau: Float,
    val delta: Float,
    val intents: List<Intent>,
    /** Problemas encontrados al validar (intenciones descartadas). Se muestran en Diagnóstico. */
    val warnings: List<String>,
) {
    data class Action(
        @SerializedName("tipo") val type: String = "",
        @SerializedName("destino") val target: String? = null,
    )

    data class Intent(
        @SerializedName("id") val id: String = "",
        @SerializedName("titulo") val title: String? = null,
        @SerializedName("accion") val action: Action = Action(),
        @SerializedName("respuesta") val reply: String? = null,
        @SerializedName("respuesta_voz") val replySpeech: String? = null,
        @SerializedName("tilt") val tilt: Int? = null,
        @SerializedName("ejemplos") val examples: List<String> = emptyList(),
    ) {
        val isOutOfDomain: Boolean get() = action.type == TYPE_OUT
        val label: String get() = title ?: id
    }

    private data class Calibration(
        @SerializedName("tau") val tau: Float = DEFAULT_TAU,
        @SerializedName("delta") val delta: Float = DEFAULT_DELTA,
    )

    private data class Raw(
        @SerializedName("version") val version: String = "",
        @SerializedName("calibracion") val calibration: Calibration? = null,
        @SerializedName("intenciones") val intents: List<Intent> = emptyList(),
    )

    fun byId(id: String): Intent? = intents.firstOrNull { it.id == id }

    /** Respuesta para una intención; null si es «fuera de dominio» (decide el LLM o la frase por defecto). */
    fun answerFor(intent: Intent): LocalBrain.Answer? {
        val a = intent.action
        val base = when (a.type) {
            TYPE_ROUTE -> LocalBrain.route(a.target.orEmpty(), intent.id)
            TYPE_TOPIC -> LocalBrain.topicOrNull(a.target.orEmpty(), intent.id)
            TYPE_FACT -> LocalBrain.factOrNull(a.target.orEmpty(), intent.id)
            TYPE_DYNAMIC -> LocalBrain.dynamicOrNull(a.target.orEmpty(), intent.id)
            TYPE_TEXT -> LocalBrain.Answer(
                display = intent.reply.orEmpty(),
                speech = intent.replySpeech ?: intent.reply.orEmpty(),
                tilt = intent.tilt ?: LocalBrain.answerTilt,
                intent = intent.id,
            )
            else -> null
        } ?: return null
        return if (intent.tilt != null) base.copy(tilt = intent.tilt) else base
    }

    /** Frases que Temi puede decir desde el JSON, para la caché de voz. */
    val speechLines: List<String>
        get() = intents.filter { it.action.type == TYPE_TEXT }.mapNotNull { it.replySpeech ?: it.reply }

    companion object {
        const val TYPE_ROUTE = "ruta"
        const val TYPE_TOPIC = "tema"
        const val TYPE_FACT = "dato"
        const val TYPE_DYNAMIC = "dinamico"
        val DYNAMIC_TARGETS = io.github.marks_jhojan.cicerone.pack.PackParser.DYNAMIC_TARGETS
        const val TYPE_TEXT = "texto"
        const val TYPE_OUT = "fuera"
        const val DEFAULT_TAU = 0.35f
        const val DEFAULT_DELTA = 0.09f
        private const val MIN_EXAMPLES = 3

        /** Valida cada acción contra el paquete activo: datos, zonas con destino y temas. */
        fun parse(json: String, facts: Set<String>, zones: Set<String>, topics: Set<String>): KnowledgeBase {
            val raw = Gson().fromJson(json, Raw::class.java) ?: Raw()
            val warnings = ArrayList<String>()
            val seen = HashSet<String>()
            val ok = raw.intents.filter { i ->
                val problem = when {
                    i.id.isBlank() -> "intención sin id"
                    !seen.add(i.id) -> "id repetido"
                    i.examples.count { TextNormalizer.normalize(it).isNotEmpty() } < MIN_EXAMPLES ->
                        "menos de $MIN_EXAMPLES ejemplos"
                    else -> actionProblem(i, facts, zones, topics)
                }
                if (problem != null) warnings += "${i.id.ifBlank { "?" }}: $problem"
                problem == null
            }
            val cal = raw.calibration ?: Calibration()
            return KnowledgeBase(raw.version, cal.tau, cal.delta, ok, warnings)
        }

        private fun actionProblem(i: Intent, facts: Set<String>, zones: Set<String>, topics: Set<String>): String? {
            val a = i.action
            return when (a.type) {
                TYPE_ROUTE -> if (a.target !in zones) "destino de ruta desconocido: ${a.target}" else null
                TYPE_TOPIC -> if (a.target !in topics) "tema desconocido: ${a.target}" else null
                TYPE_FACT -> if (a.target !in facts) "dato desconocido: ${a.target}" else null
                TYPE_DYNAMIC -> if (a.target !in DYNAMIC_TARGETS) "dato dinámico desconocido: ${a.target}" else null
                TYPE_TEXT -> if (i.reply.isNullOrBlank()) "acción texto sin respuesta" else null
                TYPE_OUT -> null
                else -> "acción desconocida: ${a.type}"
            }
        }
    }
}
