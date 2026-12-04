package io.github.marks_jhojan.cicerone.semantic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Búsqueda de preguntas frecuentes: parte léxica igual que tools/faq_eval.py y acciones resueltas con el paquete. */
class FaqBaseTest {

    private val pack = io.github.marks_jhojan.cicerone.pack.TestPacks.house()

    @org.junit.Before fun setUp() = io.github.marks_jhojan.cicerone.content.Content.set(
        io.github.marks_jhojan.cicerone.pack.PackResult.Ok(pack, emptyList()))

    private val faq = FaqBase.parse(
        """{"umbral": {"minimo": 0.92, "fuerte": 1.05, "peso_lexico": 0.3}, "preguntas": [
            {"id": "lugar", "pregunta": "¿Qué es este lugar?", "respuesta": "Una casa de pruebas."},
            {"id": "telescopio", "pregunta": "¿Qué es el telescopio refractor?", "respuesta": "Un telescopio de 1890.",
             "respuesta_voz": "Un telescopio de mil ochocientos noventa."},
            {"id": "hora", "pregunta": "¿Qué hora es?", "accion": {"tipo": "dinamico", "destino": "hora"}},
            {"id": "piano", "pregunta": "¿Tienen piano?", "accion": {"tipo": "dato", "destino": "piano"}, "tilt": 10},
            {"id": "malo", "pregunta": "¿Y esto?", "accion": {"tipo": "dato", "destino": "violin"}},
            {"id": "vacio", "pregunta": "¿Sin respuesta?"}]}""",
        pack.facts.keys,
    )

    @Test fun validaContraElPaquete() {
        assertEquals(listOf("malo: dato desconocido: violin", "vacio: sin respuesta"), faq.warnings)
        assertEquals(4, faq.items.size)
        assertEquals(0.92f, faq.minimum, 1e-6f)
        assertEquals(1.05f, faq.strong, 1e-6f)
        assertEquals(0.3f, faq.lexWeight, 1e-6f)
    }

    @Test fun cadaPreguntaTieneRespuesta() {
        for (i in faq.items) {
            val a = faq.answerFor(i)
            assertNotNull("${i.id} sin respuesta", a)
            assertEquals("faq:${i.id}", a!!.intent)
            assertTrue("${i.id}: respuesta vacía", a.display.isNotBlank() && a.speech.isNotBlank())
        }
        assertEquals("Un telescopio de mil ochocientos noventa.", faq.answerFor(faq.byId("telescopio")!!)!!.speech)
        val piano = faq.answerFor(faq.byId("piano")!!)!!
        assertEquals("Tenemos un piano de cola.", piano.display)
        assertEquals(10, piano.tilt)
    }

    @Test fun palabrasDeContenidoSinTildesNiVacias() {
        assertEquals(listOf("robot", "pequeno"), FaqBase.lexTokens("¿Tienen un robot pequeño?"))
        assertEquals(listOf("telescopio", "refractor"), FaqBase.lexTokens("qué es el telescopio refractor"))
    }

    @Test fun laParteLexicaDesempata() {
        val tele = faq.items.indexOfFirst { it.id == "telescopio" }
        // «¿Qué es este lugar?» se parece más por coseno, pero no comparte ninguna palabra de contenido
        val cosines = FloatArray(faq.items.size) { 0.5f }.also { it[0] = 0.7f; it[tele] = 0.55f }
        val owner = IntArray(faq.items.size) { it }
        val m = faq.match(cosines, owner, TextNormalizer.normalize("qué es el telescopio refractor"))!!
        assertEquals("telescopio", m.item.id)
        assertEquals(0.55f + 0.3f, m.score, 1e-5f) // las dos palabras están en la pregunta: cobertura 1
        assertFalse(m.accepted) // 0,85 < 0,92
    }
}
