package io.github.marks_jhojan.cicerone.assistant

import io.github.marks_jhojan.cicerone.content.Content
import io.github.marks_jhojan.cicerone.pack.PackResult
import io.github.marks_jhojan.cicerone.pack.TestPacks
import org.junit.Assert.assertEquals
import org.junit.Test

/** Las correcciones de dictado vienen del paquete (speech_fixes.json). */
class SpeechFixesTest {

    @Test fun correccionesDelPaquete() {
        Content.set(PackResult.Ok(TestPacks.house(), emptyList()))
        assertEquals("tienen un piano", SpeechFixes.apply("Tienen un pia no"))
        assertEquals("dato:piano", LocalBrain.answer(SpeechFixes.apply("tienen un pia no"))?.intent)
    }

    @Test fun noTocaLoDemas() {
        assertEquals("cuál es el horario", SpeechFixes.apply("Cuál es el horario", emptyList()))
    }
}
