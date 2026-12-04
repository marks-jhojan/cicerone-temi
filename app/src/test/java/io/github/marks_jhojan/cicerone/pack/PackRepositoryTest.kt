package io.github.marks_jhojan.cicerone.pack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PackRepositoryTest {

    private val assets: Map<String, String> =
        TestPacks.CORE.mapKeys { "packs/core/${it.key}" } + TestPacks.HOUSE.mapKeys { "packs/casa/${it.key}" }

    @Test fun load_readsCoreAndPack() {
        val r = PackRepository.load("casa") { assets[it] }
        assertTrue(r.toString(), r is PackResult.Ok)
        assertEquals("Soy Robi, el anfitrión de Casa de Prueba.", (r as PackResult.Ok).pack.facts.getValue("quien_eres").spoken.text)
    }

    @Test fun load_unknownPack_invalidNoCrash() {
        val r = PackRepository.load("nada") { assets[it] }
        assertEquals(PackResult.Invalid(listOf("No existe el paquete «nada» en assets/packs")), r)
    }

    @Test fun load_readerThrows_treatedAsMissing() {
        val r = PackRepository.load("casa") { path ->
            if (path.endsWith("topics.json")) throw java.io.IOException("disco roto") else assets[path]
        }
        // Sin topics.json las intenciones que apuntan a temas quedan inválidas: error claro, no excepción.
        assertTrue(r.toString(), r is PackResult.Invalid && r.errors.any { it.contains("tema desconocido: musica") })
    }
}
