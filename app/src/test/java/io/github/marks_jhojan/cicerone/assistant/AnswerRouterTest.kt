package io.github.marks_jhojan.cicerone.assistant

import io.github.marks_jhojan.cicerone.assistant.AnswerRouter.Outcome
import io.github.marks_jhojan.cicerone.assistant.AnswerRouter.Source
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.pack.TestPacks
import io.github.marks_jhojan.cicerone.semantic.FaqBase
import io.github.marks_jhojan.cicerone.semantic.KnowledgeBase
import io.github.marks_jhojan.cicerone.semantic.KnowledgeBaseTest
import io.github.marks_jhojan.cicerone.semantic.SemanticBrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AnswerRouterTest {

    private val pack = TestPacks.house()

    @Before fun setUp() = Content.set(PackResult.Ok(pack, emptyList()))

    private val kb: KnowledgeBase = KnowledgeBaseTest.kbOf(pack, """{"intenciones": [
        {"id": "ubicacion:sala", "titulo": "cómo llegar a la sala", "accion": {"tipo": "ruta", "destino": "sala"}, "ejemplos": ["a", "b", "c"]},
        {"id": "tema:musica", "titulo": "qué hay en música", "accion": {"tipo": "tema", "destino": "musica"}, "ejemplos": ["d", "e", "f"]},
        {"id": "sobre_lugar", "titulo": "qué es este lugar", "accion": {"tipo": "dato", "destino": "sobre_lugar"}, "ejemplos": ["g", "h", "i"]},
        {"id": "horario", "titulo": "el horario", "accion": {"tipo": "dato", "destino": "horario"}, "ejemplos": ["j", "k", "l"]},
        {"id": "saludo", "titulo": "saludo", "accion": {"tipo": "texto"}, "respuesta": "¡Hola!", "ejemplos": ["m", "n", "o"]},
        {"id": "fuera_de_dominio", "accion": {"tipo": "fuera"}, "ejemplos": ["p", "q", "r"]}]}""")

    private val faq = FaqBase.parse(
        """{"umbral": {"minimo": 0.92, "fuerte": 1.05}, "preguntas": [
            {"id": "moneda", "pregunta": "¿Qué moneda se usa aquí?", "respuesta": "El dólar."},
            {"id": "creador", "pregunta": "¿Quién te creó?", "accion": {"tipo": "dato", "destino": "creador"}}]}""",
        pack.facts.keys,
    )

    private fun res(v: SemanticBrain.Verdict, top: String, second: String = "horario") = SemanticBrain.Result(
        "q", "q", v, kb.byId(top)!!, 0.8f, kb.byId(second), 0.79f, 10,
    )

    private fun route(local: String?, sem: SemanticBrain.Result?): Outcome =
        AnswerRouter.route(local?.let { LocalBrain.answer(it) }, sem, kb::answerFor, faq::answerFor)

    private fun withFaq(v: SemanticBrain.Verdict, top: String, faqId: String, score: Float): SemanticBrain.Result {
        val m = FaqBase.Match(faq.byId(faqId)!!, score, 0.5f, score >= faq.minimum, score >= faq.strong)
        return res(v, top).copy(faq = m)
    }

    @Test fun sinModeloUsaLasReglas() {
        val o = route("dónde queda la sala de música", null) as Outcome.Reply
        assertEquals(Source.RULES, o.source)
        assertEquals("ubicacion:sala", o.answer.intent)
        assertEquals(Outcome.Unknown(Source.NONE), route("quién ganó el mundial", null))
    }

    @Test fun semanticoSeguroGana() {
        val o = route(null, res(SemanticBrain.Verdict.ACCEPT, "tema:musica")) as Outcome.Reply
        assertEquals(Source.SEMANTIC, o.source)
        assertEquals(LocalBrain.Action.ShowTopic("musica"), o.answer.action)
    }

    @Test fun fueraDeDominioVaAlServidor() {
        assertEquals(Outcome.Unknown(Source.SEMANTIC), route("a qué hora cierran", res(SemanticBrain.Verdict.ACCEPT, "fuera_de_dominio")))
    }

    @Test fun ambiguaDesempatanLasReglas() {
        val o = route("dónde queda la sala de música", res(SemanticBrain.Verdict.AMBIGUOUS, "tema:musica", "ubicacion:sala")) as Outcome.Reply
        assertEquals(Source.RULES, o.source)
        assertEquals("ubicacion:sala", o.answer.intent)
    }

    @Test fun ambiguaSinReglasPreguntaCual() {
        val o = route(null, res(SemanticBrain.Verdict.AMBIGUOUS, "tema:musica", "ubicacion:sala")) as Outcome.Reply
        assertEquals(Source.CLARIFY, o.source)
        assertEquals("¿Quieres saber qué hay en música o cómo llegar a la sala?", o.answer.display)
    }

    @Test fun bajaUsaLasReglas() {
        val o = route("cuál es el horario", res(SemanticBrain.Verdict.LOW, "sobre_lugar")) as Outcome.Reply
        assertEquals(Source.RULES, o.source)
        assertEquals("horario", o.answer.intent)
    }

    @Test fun datoConcretoLoDicenLasReglas() {
        val o = route("tienen un piano", res(SemanticBrain.Verdict.ACCEPT, "sobre_lugar")) as Outcome.Reply
        assertEquals(Source.RULES, o.source)
        assertEquals("dato:piano", o.answer.intent)
        val g = route(null, res(SemanticBrain.Verdict.ACCEPT, "sobre_lugar")) as Outcome.Reply
        assertEquals(Source.SEMANTIC, g.source)
    }

    @Test fun reglasYSemanticaDicenLoMismo() {
        val sem = route(null, res(SemanticBrain.Verdict.ACCEPT, "horario")) as Outcome.Reply
        val rules = route("cuál es el horario", null) as Outcome.Reply
        assertEquals(rules.answer.display, sem.answer.display)
        assertEquals(rules.answer.speech, sem.answer.speech)
    }

    @Test fun bajaConPreguntaFrecuenteAceptada() {
        val o = route(null, withFaq(SemanticBrain.Verdict.LOW, "sobre_lugar", "moneda", 0.95f)) as Outcome.Reply
        assertEquals(Source.FAQ, o.source)
        assertEquals("El dólar.", o.answer.display)
    }

    @Test fun preguntaFrecuenteDebilNoResponde() {
        assertEquals(Outcome.Unknown(Source.NONE), route(null, withFaq(SemanticBrain.Verdict.LOW, "sobre_lugar", "moneda", 0.80f)))
    }

    @Test fun fueraDeDominioPeroPreguntaFrecuente() {
        val o = route(null, withFaq(SemanticBrain.Verdict.ACCEPT, "fuera_de_dominio", "moneda", 0.97f)) as Outcome.Reply
        assertEquals(Source.FAQ, o.source)
    }

    @Test fun fuerteGanaADatoPeroNoARuta() {
        val o = route(null, withFaq(SemanticBrain.Verdict.ACCEPT, "sobre_lugar", "moneda", 1.10f)) as Outcome.Reply
        assertEquals(Source.FAQ, o.source)
        val r = route(null, withFaq(SemanticBrain.Verdict.ACCEPT, "ubicacion:sala", "moneda", 1.10f)) as Outcome.Reply
        assertEquals(Source.SEMANTIC, r.source)
        assertEquals(LocalBrain.Action.ShowRoute("sala"), r.answer.action)
    }

    @Test fun bajaConDatoConcretoMandanLasReglas() {
        val o = route("tienen un piano", withFaq(SemanticBrain.Verdict.LOW, "sobre_lugar", "moneda", 0.95f)) as Outcome.Reply
        assertEquals(Source.RULES, o.source)
        assertEquals("dato:piano", o.answer.intent)
    }

    @Test fun preguntaFrecuenteConDatoDeLaApp() {
        val o = route(null, withFaq(SemanticBrain.Verdict.LOW, "sobre_lugar", "creador", 0.99f)) as Outcome.Reply
        assertEquals(Source.FAQ, o.source)
        assertEquals(LocalBrain.factOrNull("creador")!!.display, o.answer.display)
    }

    @Test fun sinModeloSemanticoLasReglasSiguenRespondiendo() {
        // Foco de revisión 4: clon sin model.onnx → SemanticBrain no da resultado (null)
        assertTrue(route("qué hora es", null) is Outcome.Reply)
        assertEquals("tema:musica", (route("qué hay en música", null) as Outcome.Reply).answer.intent)
    }
}
