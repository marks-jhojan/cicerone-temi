package io.github.marks_jhojan.cicerone.semantic

import com.google.gson.JsonParser
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Paridad del tokenizador con Python: los input_ids deben ser IDÉNTICOS a los de Hugging Face.
 * Necesita los archivos que genera tools/export_model.py; sin ellos el test se omite (no falla).
 */
class UnigramTokenizerTest {

    private val tokenizerFile = File("src/main/assets/semantic/tokenizer.json")
    private val golden = javaClass.getResourceAsStream("/semantic/tokenizer_golden.json")

    @Test fun mismosIdsQuePython() {
        assumeTrue("Falta tokenizer.json: correr tools/export_model.py", tokenizerFile.isFile && golden != null)
        val tok = tokenizerFile.inputStream().use { UnigramTokenizer.load(it) }
        val cases = golden!!.reader().use { JsonParser.parseReader(it).asJsonArray }
        val fails = ArrayList<String>()
        for (c in cases) {
            val o = c.asJsonObject
            val text = o["texto"].asString
            val want = o["ids"].asJsonArray.map { it.asInt }
            val got = tok.encode(text, SentenceEncoder.MAX_TOKENS).toList()
            if (got != want) fails += "«$text»\n    python: $want\n    kotlin: $got"
        }
        assertTrue(
            "${fails.size} de ${cases.size()} casos distintos:\n" + fails.take(10).joinToString("\n"),
            fails.isEmpty(),
        )
    }
}
