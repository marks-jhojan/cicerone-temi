package io.github.marks_jhojan.cicerone.semantic

import io.github.marks_jhojan.cicerone.assistant.LocalBrain
import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.Pack
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.pack.TestPacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class KnowledgeBaseTest {

    companion object {
        /** Intenciones del paquete [p] validadas contra su propio contenido (como en SemanticBrain). */
        fun kbOf(p: Pack, json: String = p.intentsJson!!) = KnowledgeBase.parse(
            json, p.facts.keys, p.map?.destinations?.map { it.zoneId }?.toSet().orEmpty(), p.topics.map { it.id }.toSet(),
        )
    }

    private val pack = TestPacks.house()

    @Before fun setUp() = Content.set(PackResult.Ok(pack, emptyList()))

    @Test fun rutasYTemasUsanElPaquete() {
        val kb = kbOf(pack, """{"intenciones": [
            {"id": "ubicacion:sala", "accion": {"tipo": "ruta", "destino": "sala"}, "ejemplos": ["a", "b", "c"]},
            {"id": "tema:musica", "accion": {"tipo": "tema", "destino": "musica"}, "ejemplos": ["d", "e", "f"]},
            {"id": "piano", "accion": {"tipo": "dato", "destino": "piano"}, "ejemplos": ["g", "h", "i"]},
            {"id": "saludo", "accion": {"tipo": "texto"}, "respuesta": "¡Hola!", "ejemplos": ["j", "k", "l"]}]}""")
        assertTrue(kb.warnings.toString(), kb.warnings.isEmpty())
        assertEquals(LocalBrain.Action.ShowRoute("sala"), kb.answerFor(kb.byId("ubicacion:sala")!!)!!.action)
        assertEquals(LocalBrain.Action.ShowTopic("musica"), kb.answerFor(kb.byId("tema:musica")!!)!!.action)
        assertEquals("Tenemos un piano de cola.", kb.answerFor(kb.byId("piano")!!)!!.display)
        assertEquals(30, kb.answerFor(kb.byId("saludo")!!)!!.tilt)
    }

    @Test fun jsonDefectuoso() {
        val bad = kbOf(pack, """{"intenciones":[{"id":"x","accion":{"tipo":"ruta","destino":"luna"},"ejemplos":["a","b","c"]},
               {"id":"y","accion":{"tipo":"texto"},"ejemplos":["a","b","c"]},
               {"id":"z","accion":{"tipo":"tema","destino":"pintura"},"ejemplos":["a","b","c"]},
               {"id":"w","accion":{"tipo":"dato","destino":"sala"},"ejemplos":["a"]}]}""")
        assertEquals(0, bad.intents.size)
        assertEquals(
            listOf("x: destino de ruta desconocido: luna", "y: acción texto sin respuesta", "z: tema desconocido: pintura",
                "w: menos de 3 ejemplos"),
            bad.warnings,
        )
    }
}
