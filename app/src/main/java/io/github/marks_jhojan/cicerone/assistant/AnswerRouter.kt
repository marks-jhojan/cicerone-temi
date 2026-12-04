package io.github.marks_jhojan.cicerone.assistant

import io.github.marks_jhojan.cicerone.semantic.FaqBase
import io.github.marks_jhojan.cicerone.semantic.KnowledgeBase
import io.github.marks_jhojan.cicerone.semantic.SemanticBrain

/**
 * Decide quién responde una pregunta. Orden:
 *  1. Asistente semántico (embeddings), si está listo y seguro (ACCEPT). Si además una pregunta frecuente
 *     coincide con mucha seguridad (FUERTE) y la intención aceptada es solo texto o dato, responde la
 *     pregunta frecuente, que es más específica («¿qué es el telescopio?» frente a «exhibiciones»).
 *  2. Si duda entre dos intenciones (AMBIGUOUS): las reglas de LocalBrain desempatan; si no, una pregunta
 *     frecuente aceptada; si tampoco, Temi pregunta «¿Quieres saber X o Y?».
 *  3. Si la similitud es baja (LOW): una pregunta frecuente aceptada (salvo que las reglas hayan reconocido
 *     un dato concreto por sus claves, un lugar del croquis o la hora/fecha/clima) y, si no, LocalBrain.
 *  4. Fuera de dominio o nada de lo anterior: pregunta frecuente aceptada; servidor de IA si está
 *     autorizado; si no, la frase de «fuera de alcance». Sin modelo: solo las reglas.
 * Función pura para poder probarla sin Android (AnswerRouterTest).
 */
object AnswerRouter {

    sealed interface Outcome {
        data class Reply(val answer: LocalBrain.Answer, val source: Source) : Outcome
        /** Ni las reglas ni los embeddings la conocen: servidor de IA o OUT_OF_SCOPE. */
        data class Unknown(val source: Source) : Outcome
    }

    enum class Source { SEMANTIC, RULES, CLARIFY, FAQ, NONE }

    /** Intenciones de cortesía: no tiene sentido preguntar «¿quieres saber saludo o despedida?». */
    private val NO_CLARIFY = setOf("saludo", "despedida")

    /** Lo que las reglas reconocen con precisión: ahí no manda una pregunta frecuente de similitud media. */
    private val RULES_FIRST_IDS = setOf("hora", "fecha", "clima")

    fun route(
        local: LocalBrain.Answer?,
        semantic: SemanticBrain.Result?,
        answerFor: (KnowledgeBase.Intent) -> LocalBrain.Answer?,
        faqAnswerFor: (FaqBase.Item) -> LocalBrain.Answer? = { null },
    ): Outcome {
        if (semantic == null) return rules(local)
        val top = semantic.top
        val faq = semantic.faq
        fun faqReply(): Outcome? = faq?.takeIf { it.accepted }?.let { faqAnswerFor(it.item) }
            ?.let { Outcome.Reply(it, Source.FAQ) }
        val strongFaq = faq?.strong == true

        return when (semantic.verdict) {
            SemanticBrain.Verdict.ACCEPT -> when {
                top.isOutOfDomain -> faqReply() ?: Outcome.Unknown(Source.SEMANTIC)
                // «¿Qué es el telescopio?»: la semántica sabe que pregunta por un dato general; las reglas
                // reconocieron por sus claves cuál dato concreto es, y esa respuesta es más específica.
                local != null && local.intent.startsWith(FACT_ITEM) && top.action.type == KnowledgeBase.TYPE_FACT &&
                    "$FACT_ITEM${top.action.target}" != local.intent ->
                    Outcome.Reply(local, Source.RULES)
                strongFaq && top.id !in NO_CLARIFY &&
                    (top.action.type == KnowledgeBase.TYPE_TEXT || top.action.type == KnowledgeBase.TYPE_FACT) ->
                    faqReply() ?: semanticReply(top, local, answerFor)
                else -> semanticReply(top, local, answerFor)
            }

            SemanticBrain.Verdict.AMBIGUOUS -> {
                val second = semantic.second
                when {
                    // Las reglas coinciden con una de las dos candidatas: desempatan
                    local != null && (sameIntent(local.intent, top.id) || sameIntent(local.intent, second?.id)) ->
                        Outcome.Reply(local, Source.RULES)
                    strongFaq -> faqReply() ?: rules(local)
                    second == null || top.isOutOfDomain || second.isOutOfDomain ||
                        top.id in NO_CLARIFY || second.id in NO_CLARIFY -> faqReply() ?: rules(local)
                    else -> faqReply() ?: Outcome.Reply(clarify(top, second), Source.CLARIFY)
                }
            }

            SemanticBrain.Verdict.LOW ->
                if (local != null && rulesFirst(local.intent)) Outcome.Reply(local, Source.RULES)
                else faqReply() ?: rules(local)
        }
    }

    private fun semanticReply(
        top: KnowledgeBase.Intent,
        local: LocalBrain.Answer?,
        answerFor: (KnowledgeBase.Intent) -> LocalBrain.Answer?,
    ): Outcome = answerFor(top)?.let { Outcome.Reply(it, Source.SEMANTIC) } ?: rules(local)

    fun clarify(a: KnowledgeBase.Intent, b: KnowledgeBase.Intent): LocalBrain.Answer = LocalBrain.Answer(
        display = "¿Quieres saber ${a.label} o ${b.label}?",
        intent = "aclarar:${a.id}|${b.id}",
    )

    private fun rules(local: LocalBrain.Answer?): Outcome =
        if (local != null) Outcome.Reply(local, Source.RULES) else Outcome.Unknown(Source.NONE)

    private fun rulesFirst(intent: String): Boolean =
        intent.startsWith(FACT_ITEM) || intent.startsWith(ROUTE) || intent in RULES_FIRST_IDS

    /** Prefijos de intención de LocalBrain; las intenciones del paquete usan los mismos (ver docs/PACKS.md). */
    private const val FACT_ITEM = "dato:"
    private const val ROUTE = "ubicacion:"

    private fun sameIntent(rule: String, semantic: String?): Boolean = semantic != null && rule == semantic
}
