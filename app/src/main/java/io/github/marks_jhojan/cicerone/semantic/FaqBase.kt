package io.github.marks_jhojan.cicerone.semantic

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import io.github.marks_jhojan.cicerone.assistant.LocalBrain
import java.text.Normalizer
import kotlin.math.ln

/**
 * Preguntas frecuentes de los visitantes: las del paquete de contenido (`faq.json`) más las de
 * conversación general del paquete `core` (hora, fecha, clima, sobre el robot).
 *
 * A diferencia de las intenciones de [KnowledgeBase] (pocas clases, muchos ejemplos, clasificador), aquí hay
 * muchas preguntas con uno o pocos textos cada una, así que se buscan por vecino más cercano:
 *   puntuación = mejor coseno con la pregunta o una variante + [lexWeight] × cobertura léxica.
 * La cobertura léxica (fracción del IDF de las palabras de la consulta presente en la pregunta, sus variantes
 * o su respuesta) rescata nombres propios que el modelo no conoce (marcas, nombres de salas o de exhibiciones).
 * Debe calcular EXACTAMENTE lo mismo que tools/faq_eval.py, donde se calibran los umbrales.
 */
class FaqBase private constructor(
    val version: String,
    val minimum: Float,
    val strong: Float,
    val margin: Float,
    val lexWeight: Float,
    val items: List<Item>,
    val warnings: List<String>,
) {
    data class Item(
        @SerializedName("id") val id: String = "",
        @SerializedName("pregunta") val question: String = "",
        @SerializedName("variantes") val variants: List<String>? = null,
        @SerializedName("respuesta") val reply: String? = null,
        @SerializedName("respuesta_voz") val replySpeech: String? = null,
        @SerializedName("accion") val action: KnowledgeBase.Action? = null,
        @SerializedName("tilt") val tilt: Int? = null,
    ) {
        /** Textos que se indexan: la pregunta y sus variantes, normalizados y sin repetir. */
        val texts: List<String>
            get() = (listOf(question) + variants.orEmpty()).map { TextNormalizer.normalize(it) }
                .filter { it.isNotEmpty() }.distinct()
    }

    private data class Thresholds(
        @SerializedName("minimo") val minimum: Float = DEFAULT_MIN,
        @SerializedName("fuerte") val strong: Float = DEFAULT_STRONG,
        @SerializedName("margen") val margin: Float = 0f,
        @SerializedName("peso_lexico") val lexWeight: Float = DEFAULT_LEX_WEIGHT,
    )

    private data class Raw(
        @SerializedName("version") val version: String = "",
        @SerializedName("umbral") val thresholds: Thresholds? = null,
        @SerializedName("preguntas") val items: List<Item> = emptyList(),
    )

    /** Coincidencia de una consulta con la base (la calcula SemanticBrain con el mismo vector de la pregunta). */
    data class Match(
        val item: Item,
        val score: Float,
        /** Mejor puntuación de OTRA pregunta. */
        val second: Float,
        /** Supera el mínimo y el margen: se puede responder con ella. */
        val accepted: Boolean,
        /** Tan segura que gana incluso a una intención de texto o dato aceptada por el clasificador. */
        val strong: Boolean,
    ) {
        fun summary(): String = "faq ${item.id} %.2f/%.2f%s".format(score, second,
            if (strong) " fuerte" else if (accepted) " acepta" else " baja")
    }

    // ---------------- Parte léxica ----------------

    private val docs: List<Set<String>> = items.map { i ->
        lexTokens((listOf(i.question) + i.variants.orEmpty() + listOfNotNull(i.reply)).joinToString(" ")).toSet()
    }
    private val idf: Map<String, Double>
    private val idfUnknown: Double

    init {
        val df = HashMap<String, Int>()
        docs.forEach { d -> d.forEach { w -> df[w] = (df[w] ?: 0) + 1 } }
        val n = docs.size
        idf = df.mapValues { (_, c) -> ln((n + 1.0) / (c + 0.5)) }
        idfUnknown = ln((n + 1.0) / 0.5)
    }

    /** Fracción del IDF de las palabras de [normalized] que aparece en cada pregunta (0..1). */
    fun lexicalCoverage(normalized: String): FloatArray {
        val q = lexTokens(normalized)
        val w = q.map { idf[it] ?: idfUnknown }
        val total = w.sum()
        if (total <= 0.0) return FloatArray(items.size)
        return FloatArray(items.size) { k ->
            var s = 0.0
            for (j in q.indices) if (q[j] in docs[k]) s += w[j]
            (s / total).toFloat()
        }
    }

    /**
     * Combina los cosenos de cada texto indexado ([cosines], en el orden de [entryItem]) con la parte léxica
     * y decide. null si la base está vacía.
     */
    fun match(cosines: FloatArray, entryItem: IntArray, normalized: String): Match? {
        if (items.isEmpty()) return null
        val best = FloatArray(items.size) { -1f }
        for (e in cosines.indices) {
            val k = entryItem[e]
            if (cosines[e] > best[k]) best[k] = cosines[e]
        }
        val lex = lexicalCoverage(normalized)
        var top = 0
        for (k in items.indices) {
            best[k] += lexWeight * lex[k]
            if (best[k] > best[top]) top = k
        }
        var second = -1f
        for (k in items.indices) if (k != top && best[k] > second) second = best[k]
        val s = best[top]
        val accepted = s >= minimum && s - second >= margin
        return Match(items[top], s, second, accepted, accepted && s >= strong)
    }

    fun byId(id: String): Item? = items.firstOrNull { it.id == id }

    /** Respuesta de una pregunta: con «accion» la da la app (un dato del paquete u hora/fecha/clima/abierto). */
    fun answerFor(item: Item): LocalBrain.Answer? {
        val intent = "$INTENT_PREFIX${item.id}"
        val a = item.action
        val base = when (a?.type) {
            null -> item.reply?.takeIf { it.isNotBlank() }?.let {
                LocalBrain.Answer(display = it, speech = item.replySpeech ?: it, tilt = LocalBrain.answerTilt, intent = intent)
            }
            KnowledgeBase.TYPE_FACT -> LocalBrain.factOrNull(a.target.orEmpty(), intent)
            KnowledgeBase.TYPE_DYNAMIC -> LocalBrain.dynamicOrNull(a.target.orEmpty(), intent)
            KnowledgeBase.TYPE_ROUTE -> LocalBrain.route(a.target.orEmpty(), intent)
            KnowledgeBase.TYPE_TOPIC -> LocalBrain.topicOrNull(a.target.orEmpty(), intent)
            else -> null
        } ?: return null
        return if (item.tilt != null) base.copy(tilt = item.tilt) else base
    }

    /** Frases fijas que Temi puede decir desde aquí, para la caché de voz. */
    val speechLines: List<String>
        get() = items.filter { it.action == null }.mapNotNull { it.replySpeech ?: it.reply }

    companion object {
        const val INTENT_PREFIX = "faq:"
        private val FAQ_ACTIONS = setOf(
            KnowledgeBase.TYPE_FACT, KnowledgeBase.TYPE_DYNAMIC, KnowledgeBase.TYPE_ROUTE, KnowledgeBase.TYPE_TOPIC,
        )
        const val DEFAULT_MIN = 0.92f
        const val DEFAULT_STRONG = 1.05f
        const val DEFAULT_LEX_WEIGHT = 0.3f

        /** Palabras vacías (sin tildes), iguales a STOP de tools/faq_eval.py. */
        private val STOP = ("a al algo alguna alguno algunos ante como con cual cuales de del desde donde el ella en " +
            "entre era es esa ese eso esta este esto esta estan estas hay la las le les lo los me mi mis muy mas no " +
            "nos o para pero por porque puede puedes puedo que se si sin sobre son su sus te tiene tienen tienes tu " +
            "un una uno unos y ya yo aqui hacen hace hacer ser soy eres").split(' ').toSet()
        private val MARKS = Regex("\\p{Mn}+")

        /** Palabras de contenido: normalizadas, sin tildes, sin palabras vacías y de más de 2 letras. */
        fun lexTokens(text: String): List<String> {
            val s = MARKS.replace(Normalizer.normalize(TextNormalizer.normalize(text), Normalizer.Form.NFD), "")
            return s.split(' ').filter { it.length > 2 && it !in STOP }
        }

        /** Valida las acciones contra el paquete activo: datos, zonas con destino y temas. */
        fun parse(json: String, facts: Set<String>, zones: Set<String> = emptySet(), topics: Set<String> = emptySet()): FaqBase {
            val raw = Gson().fromJson(json, Raw::class.java) ?: Raw()
            val warnings = ArrayList<String>()
            val seen = HashSet<String>()
            val ok = raw.items.filter { i ->
                val a = i.action
                val problem = when {
                    i.id.isBlank() -> "pregunta sin id"
                    !seen.add(i.id) -> "id repetido"
                    i.texts.isEmpty() -> "pregunta vacía"
                    a == null && i.reply.isNullOrBlank() -> "sin respuesta"
                    a != null && a.type == KnowledgeBase.TYPE_FACT && a.target !in facts ->
                        "dato desconocido: ${a.target}"
                    a != null && a.type == KnowledgeBase.TYPE_DYNAMIC && a.target !in KnowledgeBase.DYNAMIC_TARGETS ->
                        "dato dinámico desconocido: ${a.target}"
                    a != null && a.type == KnowledgeBase.TYPE_ROUTE && a.target !in zones -> "ruta desconocida: ${a.target}"
                    a != null && a.type == KnowledgeBase.TYPE_TOPIC && a.target !in topics -> "tema desconocido: ${a.target}"
                    a != null && a.type !in FAQ_ACTIONS -> "acción no admitida: ${a.type}"
                    else -> null
                }
                if (problem != null) warnings += "${i.id.ifBlank { "?" }}: $problem"
                problem == null
            }
            val t = raw.thresholds ?: Thresholds()
            return FaqBase(raw.version, t.minimum, t.strong, t.margin, t.lexWeight, ok, warnings)
        }
    }
}
