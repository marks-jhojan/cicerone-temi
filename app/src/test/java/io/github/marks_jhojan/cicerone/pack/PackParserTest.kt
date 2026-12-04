package io.github.marks_jhojan.cicerone.pack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PackParserTest {

    private fun parse(files: Map<String, String> = TestPacks.HOUSE) = PackParser.parse(files, TestPacks.CORE)

    private fun errors(files: Map<String, String>): List<String> =
        (parse(files) as? PackResult.Invalid)?.errors ?: error("se esperaba Invalid y fue ${parse(files)}")

    private fun with(file: String, json: String) = TestPacks.HOUSE + (file to json)

    @Test fun parse_validPack_ok() {
        val r = parse()
        assertTrue(r.toString(), r is PackResult.Ok)
        val p = (r as PackResult.Ok).pack
        assertEquals("casa", p.meta.id)
        assertEquals(Accent.GREEN, p.meta.accent)
        assertEquals(listOf("casa", "prueba"), p.meta.placeKeys)
        assertEquals(setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY),
            p.meta.hours.single().days)
        assertEquals(9 * 60, p.meta.hours.single().openMinute)
        assertEquals(2, p.topics.size)
        assertEquals(Topic.Group.EXTRA, p.topic("talleres")!!.group)
        assertEquals(listOf("piano", "teclado"), p.facts.getValue("piano").keys)
        assertEquals(1, p.speechFixes.size)
    }

    @Test fun parse_templatesFilledFromMeta() {
        val p = TestPacks.house()
        assertEquals("Casa de Prueba es un lugar de pruebas en Villa Test.", p.facts.getValue("sobre_lugar").spoken.text)
        assertEquals("Soy Robi, el anfitrión de Casa de Prueba.", p.facts.getValue("quien_eres").spoken.text)
        assertEquals("Esto es la Casa.", p.dialogues.line(Dialogues.OPEN_EXPLORER).text)
        assertEquals(listOf("Hola, soy Robi."), p.dialogues.greetings)
    }

    @Test fun parse_templateValueIsJsonEscaped() {
        val pack = TestPacks.HOUSE.getValue(PackParser.PACK).replace("\"Casa de Prueba\"", "\"Casa \\\"La Prueba\\\"\"")
        val p = (parse(with(PackParser.PACK, pack)) as PackResult.Ok).pack
        assertEquals("Casa \"La Prueba\" es un lugar de pruebas en Villa Test.", p.facts.getValue("sobre_lugar").spoken.text)
    }

    @Test fun parse_speechDefaultsToText() {
        val p = TestPacks.house()
        assertEquals("Escribe a hola@ejemplo.com.", p.facts.getValue("contacto").spoken.speech)
        assertEquals("Abrimos de nueve a cinco.", p.facts.getValue("horario").spoken.speech)
        assertEquals("Hay talleres cada sábado.", p.topic("talleres")!!.spoken.speech)
    }

    @Test fun parse_packFactOverridesCore() {
        val facts = TestPacks.HOUSE.getValue(PackParser.FACTS).replace(
            "\"datos\": [", "\"datos\": [{\"id\": \"saludo\", \"texto\": \"¡Bienvenido a la Casa!\"},")
        val p = (parse(with(PackParser.FACTS, facts)) as PackResult.Ok).pack
        assertEquals("¡Bienvenido a la Casa!", p.facts.getValue("saludo").spoken.text)
    }

    @Test fun parse_coreDialoguesOverriddenByPack() {
        val dlg = """{"saludos": ["¡Pasa, pasa!"], "lineas": {"chat_pensando": "Un segundito."}}"""
        val p = (parse(with(PackParser.DIALOGUES, dlg)) as PackResult.Ok).pack
        assertEquals(listOf("¡Pasa, pasa!"), p.dialogues.greetings)
        assertEquals("Un segundito.", p.dialogues.line(Dialogues.CHAT_THINKING).text)
        assertEquals("Error.", p.dialogues.line(Dialogues.CHAT_ERROR).text)
    }

    @Test fun parse_faqAndIntentsMergedWithCore() {
        val p = TestPacks.house()
        val faq = com.google.gson.JsonParser.parseString(p.faqJson).asJsonObject
        assertEquals(3, faq.getAsJsonArray("preguntas").size())
        assertEquals(0.9, faq.getAsJsonObject("umbral").get("minimo").asDouble, 1e-9)
        val kb = com.google.gson.JsonParser.parseString(p.intentsJson).asJsonObject
        assertEquals(2, kb.getAsJsonArray("intenciones").size())
    }

    @Test fun parse_packItemReplacesCoreItemWithSameId() {
        val faq = """{"preguntas": [{"id": "c1", "pregunta": "¿Qué hora es?", "respuesta": "La hora del paquete."}]}"""
        val p = (parse(with(PackParser.FAQ, faq)) as PackResult.Ok).pack
        val items = com.google.gson.JsonParser.parseString(p.faqJson).asJsonObject.getAsJsonArray("preguntas")
        assertEquals(1, items.size())
        assertEquals("La hora del paquete.", items[0].asJsonObject.get("respuesta").asString)
    }

    @Test fun parse_missingPackJson_invalid() {
        assertEquals(listOf("pack.json requerido"), errors(TestPacks.HOUSE - PackParser.PACK))
    }

    @Test fun parse_malformedJson_invalidWithFileName() {
        val e = errors(with(PackParser.TOPICS, "{\"temas\": [ {\"id\": "))
        assertTrue(e.toString(), e.first().startsWith("topics.json: JSON mal formado"))
    }

    @Test fun parse_missingRequiredFact_invalid() {
        val facts = TestPacks.HOUSE.getValue(PackParser.FACTS).replace("\"id\": \"contacto\"", "\"id\": \"contactos\"")
        assertTrue(errors(with(PackParser.FACTS, facts)).contains("facts.json: falta el dato obligatorio «contacto»"))
    }

    @Test fun parse_faqFactTargetMissing_invalid() {
        val faq = TestPacks.HOUSE.getValue(PackParser.FAQ).replace("\"destino\": \"piano\"", "\"destino\": \"violin\"")
        assertTrue(errors(with(PackParser.FAQ, faq)).contains("faq.json p1: dato desconocido: violin"))
    }

    @Test fun parse_intentRouteTargetMissing_invalid() {
        val kb = TestPacks.HOUSE.getValue(PackParser.INTENTS).replace("\"destino\": \"sala\"", "\"destino\": \"cocina\"")
        assertTrue(errors(with(PackParser.INTENTS, kb)).contains("intents.json ubicacion:sala: ruta desconocida: cocina"))
    }

    @Test fun parse_hoursInvalidTime_invalid() {
        val pack = TestPacks.HOUSE.getValue(PackParser.PACK).replace("\"17:00\"", "\"25:00\"")
        assertTrue(errors(with(PackParser.PACK, pack)).any { it.contains("hora inválida «25:00»") })
    }

    @Test fun parse_hoursOpenAfterClose_invalid() {
        val pack = TestPacks.HOUSE.getValue(PackParser.PACK).replace("\"09:00\"", "\"18:00\"")
        assertTrue(errors(with(PackParser.PACK, pack)).any { it.contains("«abre» debe ser antes de «cierra»") })
    }

    @Test fun parse_unknownTimeZone_invalid() {
        val pack = TestPacks.HOUSE.getValue(PackParser.PACK).replace("America/Guayaquil", "Marte/Olimpo")
        assertTrue(errors(with(PackParser.PACK, pack)).any { it.contains("zona horaria desconocida") })
    }

    @Test fun parse_unknownEnum_listsAllowedValues() {
        val topics = TestPacks.HOUSE.getValue(PackParser.TOPICS).replace("\"circuito\"", "\"cohete\"")
        assertTrue(errors(with(PackParser.TOPICS, topics)).any { it.contains("«animacion» = «cohete» no existe (usa: brazo,") })
    }

    @Test fun parse_destinationZoneMissing_invalid() {
        val map = TestPacks.HOUSE.getValue(PackParser.MAP).replace("\"zona\": \"sala\"", "\"zona\": \"azotea\"")
        val e = errors(with(PackParser.MAP, map))
        assertTrue(e.toString(), e.any { it.contains("la zona «azotea» no existe") })
    }

    @Test fun parse_pointOutOfRange_invalid() {
        val map = TestPacks.HOUSE.getValue(PackParser.MAP).replace("[0.25,0.25]", "[1.25,0.25]")
        assertTrue(errors(with(PackParser.MAP, map)).any { it.contains("fuera de 0…1") })
    }

    @Test fun parse_badRegex_invalid() {
        assertTrue(errors(with(PackParser.SPEECH_FIXES, """{"correcciones": [{"patron": "(", "reemplazo": "x"}]}"""))
            .any { it.contains("expresión regular inválida") })
    }

    @Test fun parse_noMap_ok_mapNull() {
        val files = TestPacks.HOUSE - PackParser.MAP - PackParser.FAQ - PackParser.INTENTS
        val r = parse(files) as PackResult.Ok
        assertNull(r.pack.map)
        assertTrue(r.warnings.any { it.startsWith("map.json") })
    }

    @Test fun allSpeech_includesEveryFixedLine() {
        val s = TestPacks.house().allSpeech
        assertTrue("Abrimos de nueve a cinco." in s)
        assertTrue("La sala está al fondo." in s)
        assertTrue("Hola, soy Robi." in s)
        assertEquals(s.distinct(), s)
    }
}
