package io.github.marks_jhojan.cicerone.pack

import io.github.marks_jhojan.cicerone.assistant.LocalBrain
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.semantic.FaqBase
import io.github.marks_jhojan.cicerone.semantic.KnowledgeBaseTest
import io.github.marks_jhojan.cicerone.semantic.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** El paquete de ejemplo real (assets/packs/museo-demo + core): válido, completo y coherente con las reglas. */
class MuseumPackTest {

    private val assets = File("src/main/assets")

    private fun load(): PackResult =
        PackRepository.load(PackRepository.DEFAULT_ID) { path -> File(assets, path).takeIf { it.isFile }?.readText() }

    private val pack: Pack get() = (load() as PackResult.Ok).pack

    @Before fun setUp() = Content.set(load())

    @Test fun cargaSinErroresNiAvisos() {
        val r = load()
        assertTrue(r.toString(), r is PackResult.Ok)
        assertEquals(emptyList<String>(), (r as PackResult.Ok).warnings)
    }

    @Test fun rutasDentroDelPlanoYConPasos() {
        val map = pack.map!!
        assertEquals(5, map.destinations.size)
        for (d in map.destinations) {
            assertTrue(d.zoneId, d.route.all { it.x in 0f..1f && it.y in 0f..1f })
            assertTrue(d.zoneId, d.steps.isNotEmpty())
            assertEquals("la ruta empieza en el robot", map.robot, d.route.first())
        }
    }

    @Test fun intencionesValidasYConRespuesta() {
        val kb = KnowledgeBaseTest.kbOf(pack)
        assertEquals(emptyList<String>(), kb.warnings)
        assertTrue(kb.intents.size >= 20)
        for (i in kb.intents) {
            val a = kb.answerFor(i)
            if (i.isOutOfDomain) assertNull(i.id, a) else {
                assertNotNull("${i.id} sin respuesta", a)
                assertTrue("${i.id}: respuesta vacía", a!!.display.isNotBlank() && a.speech.isNotBlank())
            }
        }
    }

    @Test fun ejemplosSinRepetirEntreIntenciones() {
        val owner = HashMap<String, String>()
        for (i in KnowledgeBaseTest.kbOf(pack).intents) for (e in i.examples) {
            val prev = owner.put(TextNormalizer.normalize(e), i.id)
            assertTrue("«$e» está en $prev y en ${i.id}", prev == null || prev == i.id)
        }
    }

    @Test fun preguntasFrecuentesValidasYSinLeerSimbolos() {
        val p = pack
        val faq = FaqBase.parse(p.faqJson!!, p.facts.keys, p.map!!.destinations.map { it.zoneId }.toSet(), p.topics.map { it.id }.toSet())
        assertEquals(emptyList<String>(), faq.warnings)
        for (i in faq.items) {
            val a = faq.answerFor(i)
            assertNotNull("${i.id} sin respuesta", a)
            // La voz no debe leer correos, horas ni marcadores sin convertir
            assertFalse("${i.id}: «${a!!.speech}»", a.speech.contains("@") || a.speech.contains("{") ||
                Regex("\\d:\\d").containsMatchIn(a.speech))
        }
        // El paquete reemplaza la pregunta del wifi de core (mismo id)
        assertEquals("Sí, la red se llama Aurora Visitantes y no tiene clave.", faq.answerFor(faq.byId("c_wifi")!!)!!.display)
    }

    @Test fun vozSinSimbolosQueElTtsLeaMal() {
        for (s in pack.allSpeech) {
            assertFalse("«$s»", s.contains("@") || s.contains("{") || Regex("\\d:\\d").containsMatchIn(s))
        }
    }

    @Test fun reglasSobreElMuseo() {
        fun intent(q: String) = LocalBrain.answer(q)?.intent
        assertEquals("ubicacion:universo", intent("dónde queda el planetario"))
        assertEquals("dato:planetario", intent("qué es el planetario"))
        assertEquals("ubicacion:cafeteria", intent("cómo llego a la cafetería"))
        assertEquals("dato:cafeteria_info", intent("hay cafetería"))
        assertEquals("dato:entradas", intent("cuánto cuesta la entrada"))
        assertEquals("tema:robotica", intent("qué hay en el taller de robótica"))
        assertEquals("tema:talleres", intent("tienen talleres los sábados"))
        assertEquals("dato:theremin", intent(io.github.marks_jhojan.cicerone.assistant.SpeechFixes.apply("qué es el terremín")))
        assertEquals("sobre_lugar", intent("qué es el museo aurora"))
        assertEquals("ubicacion:entrada", intent("dónde está la salida"))
    }
}
