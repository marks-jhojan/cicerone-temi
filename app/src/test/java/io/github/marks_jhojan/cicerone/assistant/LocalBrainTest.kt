package io.github.marks_jhojan.cicerone.assistant

import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.PackParser
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.pack.TestPacks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Reglas genéricas sobre el paquete de prueba «Casa de Prueba» (TestPacks): preguntas como las
 * transcribe Vosk (minúsculas, sin signos) y como las escribiría un visitante.
 */
class LocalBrainTest {

    private val savedClock = LocalBrain.clock
    private val savedWeather = LocalBrain.weather

    @Before fun setUp() = Content.set(PackResult.Ok(TestPacks.house(), emptyList()))

    @After fun tearDown() {
        LocalBrain.clock = savedClock
        LocalBrain.weather = savedWeather
    }

    private fun intent(q: String) = LocalBrain.answer(q)?.intent

    /** Reloj fijo en la zona horaria del lugar (America/Guayaquil, UTC-5). */
    private fun at(year: Int, month: Int, day: Int, h: Int, m: Int, tz: String = "America/Guayaquil") {
        LocalBrain.clock = {
            Calendar.getInstance(TimeZone.getTimeZone(tz)).apply { clear(); set(year, month, day, h, m, 0) }
        }
    }

    @Test fun ubicaciones() {
        assertEquals("ubicacion:sala", intent("¿Dónde queda la sala de música?"))
        assertEquals("ubicacion:sala", intent("hola robot como llego a musica"))
        assertEquals("ubicacion:entrada", intent("por donde es la salida"))
        assertEquals("ubicacion:entrada", intent("dónde estoy"))
        assertEquals("ubicacion:fuera_del_mapa", intent("dónde está el baño"))
    }

    @Test fun rutaAbreElCroquis() {
        val a = LocalBrain.answer("dónde queda la sala de música")!!
        assertEquals(LocalBrain.Action.ShowRoute("sala"), a.action)
        assertEquals("Camina al fondo. Gira a la izquierda.", a.display)
        assertEquals("La sala está al fondo.", a.speech)
        assertEquals(20, a.tilt)
    }

    @Test fun pasilloNoEsDestino() {
        assertNull(LocalBrain.answer("dónde está el pasillo")?.action)
    }

    @Test fun datosPorClaves() {
        assertEquals("dato:piano", intent("tienen un piano"))
        assertEquals("dato:piano", intent("qué teclados hay"))
    }

    @Test fun temasPorClavesOZona() {
        val a = LocalBrain.answer("qué hay en música")!!
        assertEquals("tema:musica", a.intent)
        assertEquals(LocalBrain.Action.ShowTopic("musica"), a.action)
    }

    @Test fun datosDelLugar() {
        assertEquals("horario", intent("¿Cuál es el horario?"))
        assertEquals("horario", intent("a qué hora cierran"))
        assertEquals("contacto", intent("a qué correo puedo escribir"))
        assertEquals("sobre_lugar", intent("¿Qué es la Casa de Prueba?"))
        assertEquals("sobre_lugar", intent("dónde estamos"))
        assertEquals("quien_eres", intent("cómo te llamas"))
        assertEquals("ayuda", intent("qué puedes hacer"))
        assertEquals("Abrimos de nueve a cinco.", LocalBrain.answer("cuál es el horario")!!.speech)
    }

    @Test fun conversacionGeneral() {
        assertEquals("hora", intent("¿Qué hora es?"))
        assertEquals("fecha", intent("qué día es hoy"))
        assertEquals("clima", intent("va a llover hoy"))
        assertEquals("estado", intent("hola cómo estás"))
        assertEquals("edad", intent("cuántos años tienes"))
        assertEquals("creador", intent("quién te creó"))
        assertEquals("inteligente", intent("eres inteligente"))
        assertEquals("idioma", intent("hablas español"))
        assertEquals("Me programó el equipo de pruebas.", LocalBrain.answer("quién te hizo")!!.display)
    }

    @Test fun cortesiaYFueraDeAlcance() {
        assertEquals("saludo", intent("hola"))
        assertEquals("despedida", intent("muchas gracias"))
        assertNull(intent("quién ganó el mundial de 2022"))
        assertNull(intent(""))
        assertEquals("No lo sé.", LocalBrain.OUT_OF_SCOPE.display)
        assertEquals("vacio", LocalBrain.DIDNT_HEAR.intent)
    }

    @Test fun horaYFechaConElReloj() {
        at(2026, Calendar.NOVEMBER, 12, 13, 5)
        val h = LocalBrain.answer("qué hora es")!!
        assertEquals("Es la 1:05 de la tarde.", h.display)
        assertEquals("Es la una y 5 de la tarde.", h.speech)
        at(2026, Calendar.NOVEMBER, 12, 11, 30)
        assertEquals("Son las 11 y media de la mañana.", LocalBrain.answer("qué horas son")!!.speech)
        assertEquals("Hoy es jueves 12 de noviembre de 2026.", LocalBrain.answer("qué día es hoy")!!.display)
    }

    @Test fun abiertoSegunElHorarioDelPaquete() {
        fun open(day: Int, h: Int, m: Int): String {
            at(2026, Calendar.NOVEMBER, day, h, m)
            return LocalBrain.dynamicOrNull("abierto")!!.display
        }
        assertEquals("Sí, estamos abiertos. Hoy atendemos hasta las 17:00.", open(18, 10, 0)) // miércoles
        assertEquals("Todavía no. Hoy abrimos a las 9:00.", open(18, 8, 30))
        assertEquals("Ya cerramos por hoy. Abrimos de 9:00 a 17:00.", open(18, 17, 0))
        assertEquals("Hoy no atendemos. Abrimos de 9:00 a 17:00.", open(21, 10, 0)) // sábado
        at(2026, Calendar.NOVEMBER, 18, 10, 0)
        val speech = LocalBrain.dynamicOrNull("abierto")!!.speech
        assertEquals("Sí, estamos abiertos. Hoy atendemos hasta las 5 de la tarde.", speech)
        assertFalse(speech.contains(":"))
        assertEquals("abierto", intent("está abierto ahora"))
    }

    @Test fun abiertoUsaLaZonaHorariaDelPaqueteNoLaDelRobot() {
        // 13:30 en UTC = 8:30 en el lugar (UTC-5): todavía cerrado, aunque el robot marque las 13:30
        at(2026, Calendar.NOVEMBER, 18, 13, 30, tz = "UTC")
        assertEquals("Todavía no. Hoy abrimos a las 9:00.", LocalBrain.dynamicOrNull("abierto")!!.display)
    }

    @Test fun climaSinInternetNoInventa() {
        LocalBrain.weather = LocalBrain.WeatherSource.None
        val a = LocalBrain.answer("qué clima hace")!!
        assertEquals("Ahora no tengo conexión para consultar el clima. Suele ser templado.", a.display)
        assertEquals("Ahora no tengo conexión para consultar el clima. Suele ser templado, de verdad.", a.speech)
        LocalBrain.weather = object : LocalBrain.WeatherSource {
            override fun reading() = LocalBrain.WeatherSource.Reading(16.4, "nublado")
        }
        assertEquals("En Villa Test ahora está nublado y hace 16 °C.", LocalBrain.answer("qué clima hace")!!.display)
    }

    @Test fun sinPaqueteNoSeCae() {
        Content.set(PackResult.Invalid(listOf("roto")))
        assertEquals(LocalBrain.NO_CONTENT, LocalBrain.answer("dónde está la sala"))
        assertNull(LocalBrain.dynamicOrNull("hora"))
        assertEquals(LocalBrain.NO_CONTENT, LocalBrain.OUT_OF_SCOPE)
    }

    @Test fun pocoContenidoTambienFunciona() {
        // Paquete sin croquis ni temas: las rutas y temas no responden, el resto sí
        val files = TestPacks.HOUSE - PackParser.MAP - PackParser.TOPICS - PackParser.FAQ - PackParser.INTENTS
        Content.set(PackParser.parse(files, TestPacks.CORE))
        assertNull(LocalBrain.answer("dónde queda la sala de música")?.action)
        assertEquals("horario", intent("cuál es el horario"))
        assertNull(LocalBrain.answer("dónde estoy")?.action)
    }
}
