package io.github.marks_jhojan.cicerone.semantic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mismos casos y resultados que normalize() de tools/semantic_common.py (comprobados en Python). */
class TextNormalizerTest {
    @Test fun igualQuePython() {
        assertEquals("dónde está la impresora 3d", TextNormalizer.normalize("¿Dónde está la Impresora 3D?"))
        assertEquals("cómo llego a robótica", TextNormalizer.normalize("Hola, robot: cómo llego a ROBÓTICA"))
        assertEquals("año 2026 qué tal", TextNormalizer.normalize("año_2026  ¡qué tal!"))
        assertEquals("ñandú", TextNormalizer.normalize("Ñandú"))
        assertEquals("", TextNormalizer.normalize("  ¿?  "))
    }
}
