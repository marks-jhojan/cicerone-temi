package io.github.marks_jhojan.cicerone.semantic

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.InputStream
import java.io.InputStreamReader
import java.text.Normalizer

/**
 * Tokenizador SentencePiece Unigram (el de XLM-RoBERTa) leído de un `tokenizer.json` de Hugging Face.
 *
 * Es Kotlin puro (sin librerías nativas) para poder comprobarlo en un test unitario contra los
 * `input_ids` que genera Python (tools/export_model.py → tokenizer_golden.json). Si el tokenizador
 * no coincide con el de Python, el modelo calcula otros vectores sin dar error: por eso existe el test.
 *
 * Soporta lo que usan los modelos multilingües de Sentence Transformers:
 *  - normalizer: Sequence, Precompiled (≈ NFKC), NFKC/NFC/NFD/NFKD, Lowercase, Strip, Replace, Prepend
 *  - pre_tokenizer: Sequence, Metaspace, WhitespaceSplit
 *  - model: Unigram (Viterbi; desconocido = puntaje mínimo − 10, desconocidos seguidos se funden)
 *  - post_processor: TemplateProcessing, RobertaProcessing, BertProcessing
 * Cualquier otra pieza falla al cargar, para que el error se vea en vez de tokenizar mal.
 */
class UnigramTokenizer private constructor(
    private val pieceIds: HashMap<String, Int>,
    private val scores: DoubleArray,
    private val unkId: Int,
    private val maxPieceLen: Int,
    private val normalizers: List<(String) -> String>,
    private val preTokenizers: List<(List<String>) -> List<String>>,
    private val prefixIds: IntArray,
    private val suffixIds: IntArray,
) {
    val vocabSize: Int get() = scores.size
    private val unkScore: Double = (scores.minOrNull() ?: 0.0) - UNK_PENALTY

    /** `input_ids` con los tokens especiales, truncados a [maxLen] como `truncation=True` en Python. */
    fun encode(text: String, maxLen: Int = 128): IntArray {
        var s = text
        for (n in normalizers) s = n(s)
        var words = listOf(s)
        for (p in preTokenizers) words = p(words)
        val body = ArrayList<Int>()
        for (w in words) if (w.isNotEmpty()) viterbi(w, body)
        val room = (maxLen - prefixIds.size - suffixIds.size).coerceAtLeast(0)
        val out = IntArray(prefixIds.size + minOf(body.size, room) + suffixIds.size)
        var k = 0
        for (id in prefixIds) out[k++] = id
        for (i in 0 until minOf(body.size, room)) out[k++] = body[i]
        for (id in suffixIds) out[k++] = id
        return out
    }

    private fun viterbi(s: String, out: MutableList<Int>) {
        val n = s.length
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val backStart = IntArray(n + 1) { -1 }
        val backId = IntArray(n + 1) { -1 }
        best[0] = 0.0
        var i = 0
        while (i < n) {
            val cpLen = Character.charCount(s.codePointAt(i))
            if (best[i] != Double.NEGATIVE_INFINITY) {
                var singleChar = false
                val maxLen = minOf(maxPieceLen, n - i)
                for (len in 1..maxLen) {
                    val end = i + len
                    if (end < n && Character.isLowSurrogate(s[end])) continue
                    val id = pieceIds[s.substring(i, end)] ?: continue
                    if (len == cpLen) singleChar = true
                    val sc = best[i] + scores[id]
                    if (sc > best[end]) {
                        best[end] = sc; backStart[end] = i; backId[end] = id
                    }
                }
                if (!singleChar) {
                    val end = i + cpLen
                    val sc = best[i] + unkScore
                    if (sc > best[end]) {
                        best[end] = sc; backStart[end] = i; backId[end] = unkId
                    }
                }
            }
            i += cpLen
        }
        val ids = ArrayList<Int>()
        var pos = n
        while (pos > 0) {
            val id = backId[pos]
            check(id >= 0) { "Viterbi sin camino en «$s»" }
            // Desconocidos seguidos se funden en uno (fuse_unk, como Hugging Face)
            if (!(id == unkId && ids.isNotEmpty() && ids.last() == unkId)) ids.add(id)
            pos = backStart[pos]
        }
        ids.reverse()
        out.addAll(ids)
    }

    companion object {
        private const val UNK_PENALTY = 10.0

        fun load(input: InputStream): UnigramTokenizer {
            var normalizer: JsonElement? = null
            var preTokenizer: JsonElement? = null
            var post: JsonElement? = null
            val specials = HashMap<String, Int>()
            val pieceIds = HashMap<String, Int>(300_000)
            val scores = ArrayList<Double>(300_000)
            var unkId = -1
            var modelType: String? = null
            var maxPieceLen = 1

            JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { r ->
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "normalizer" -> normalizer = JsonParser.parseReader(r)
                        "pre_tokenizer" -> preTokenizer = JsonParser.parseReader(r)
                        "post_processor" -> post = JsonParser.parseReader(r)
                        "added_tokens" -> {
                            val arr = JsonParser.parseReader(r)
                            if (arr.isJsonArray) arr.asJsonArray.forEach {
                                val o = it.asJsonObject
                                specials[o["content"].asString] = o["id"].asInt
                            }
                        }
                        "model" -> {
                            r.beginObject()
                            while (r.hasNext()) {
                                when (r.nextName()) {
                                    "type" -> modelType = r.nextString()
                                    "unk_id" -> {
                                        if (r.peek() == JsonToken.NULL) { r.nextNull() } else { unkId = r.nextInt() }
                                    }
                                    "byte_fallback" -> {
                                        if (r.peek() == JsonToken.BOOLEAN) {
                                            require(!r.nextBoolean()) { "byte_fallback no está soportado" }
                                        } else {
                                            r.skipValue()
                                        }
                                    }
                                    "vocab" -> {
                                        r.beginArray()
                                        while (r.hasNext()) {
                                            r.beginArray()
                                            val piece = r.nextString()
                                            val score = r.nextDouble()
                                            r.endArray()
                                            pieceIds.putIfAbsent(piece, scores.size)
                                            scores.add(score)
                                            if (piece.length > maxPieceLen) maxPieceLen = piece.length
                                        }
                                        r.endArray()
                                    }
                                    else -> r.skipValue()
                                }
                            }
                            r.endObject()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            require(modelType == "Unigram") { "Se esperaba un tokenizador Unigram y es $modelType" }
            require(unkId >= 0) { "El tokenizador no define unk_id" }

            val norms = ArrayList<(String) -> String>()
            normalizer?.let { addNormalizer(it, norms) }
            val pres = ArrayList<(List<String>) -> List<String>>()
            preTokenizer?.let { addPreTokenizer(it, pres) }
            val (prefix, suffix) = postIds(post, specials)
            return UnigramTokenizer(
                pieceIds, scores.toDoubleArray(), unkId, maxPieceLen, norms, pres, prefix, suffix,
            )
        }

        private fun addNormalizer(e: JsonElement, out: MutableList<(String) -> String>) {
            if (e.isJsonNull) return
            val o = e.asJsonObject
            when (val type = o["type"].asString) {
                "Sequence" -> o["normalizers"].asJsonArray.forEach { addNormalizer(it, out) }
                // El charsmap de SentencePiece (nmt_nfkc) es NFKC con unos pocos ajustes de espacios y
                // caracteres de control. Tras TextNormalizer el texto solo trae letras, dígitos y espacios,
                // donde coinciden; el test de paridad lo comprueba con los casos de Python.
                "Precompiled", "NFKC" -> out.add { Normalizer.normalize(it, Normalizer.Form.NFKC) }
                "NFC" -> out.add { Normalizer.normalize(it, Normalizer.Form.NFC) }
                "NFD" -> out.add { Normalizer.normalize(it, Normalizer.Form.NFD) }
                "NFKD" -> out.add { Normalizer.normalize(it, Normalizer.Form.NFKD) }
                "Lowercase" -> out.add { it.lowercase() }
                "Strip" -> {
                    val left = o["strip_left"]?.asBoolean ?: true
                    val right = o["strip_right"]?.asBoolean ?: true
                    out.add { s -> s.let { if (left) it.trimStart() else it }.let { if (right) it.trimEnd() else it } }
                }
                "Prepend" -> {
                    val p = o["prepend"].asString
                    out.add { if (it.isEmpty()) it else p + it }
                }
                "Replace" -> {
                    val content = o["content"].asString
                    val pat = o["pattern"].asJsonObject
                    out.add(when {
                        pat.has("String") -> { val lit = pat["String"].asString; { s: String -> s.replace(lit, content) } }
                        pat.has("Regex") -> {
                            val re = Regex(pat["Regex"].asString)
                            val repl = Regex.escapeReplacement(content);
                            { s: String -> re.replace(s, repl) }
                        }
                        else -> error("Patrón de Replace no soportado: $pat")
                    })
                }
                else -> error("Normalizador no soportado: $type")
            }
        }

        private fun addPreTokenizer(e: JsonElement, out: MutableList<(List<String>) -> List<String>>) {
            if (e.isJsonNull) return
            val o = e.asJsonObject
            when (val type = o["type"].asString) {
                "Sequence" -> o["pretokenizers"].asJsonArray.forEach { addPreTokenizer(it, out) }
                "WhitespaceSplit" -> out.add { words -> words.flatMap { w -> w.split(Regex("\\s+")).filter { it.isNotEmpty() } } }
                "Metaspace" -> {
                    val rep = o["replacement"]?.asString ?: "▁"
                    val scheme = o["prepend_scheme"]?.asString
                        ?: if (o["add_prefix_space"]?.asBoolean != false) "always" else "never"
                    val split = o["split"]?.asBoolean ?: true
                    out.add { words ->
                        words.flatMapIndexed { idx, w ->
                            var s = w.replace(" ", rep)
                            val prepend = scheme == "always" || (scheme == "first" && idx == 0)
                            if (prepend && !s.startsWith(rep)) s = rep + s
                            if (split) splitBefore(s, rep) else listOf(s)
                        }
                    }
                }
                else -> error("Pre-tokenizador no soportado: $type")
            }
        }

        /** "▁a▁b" → ["▁a", "▁b"]: cada ▁ abre una palabra nueva (MergedWithNext). */
        private fun splitBefore(s: String, rep: String): List<String> {
            val parts = ArrayList<String>()
            var start = 0
            var i = s.indexOf(rep, 1)
            while (i >= 0) {
                parts += s.substring(start, i)
                start = i
                i = s.indexOf(rep, i + rep.length)
            }
            parts += s.substring(start)
            return parts.filter { it.isNotEmpty() }
        }

        private fun postIds(post: JsonElement?, specials: Map<String, Int>): Pair<IntArray, IntArray> {
            if (post == null || post.isJsonNull) return IntArray(0) to IntArray(0)
            val o = post.asJsonObject
            return when (val type = o["type"].asString) {
                "TemplateProcessing" -> {
                    val sp = o["special_tokens"]?.asJsonObject ?: JsonObject()
                    val before = ArrayList<Int>()
                    val after = ArrayList<Int>()
                    var seenSeq = false
                    o["single"].asJsonArray.forEach { item ->
                        val io = item.asJsonObject
                        when {
                            io.has("Sequence") -> seenSeq = true
                            io.has("SpecialToken") -> {
                                val name = io["SpecialToken"].asJsonObject["id"].asString
                                val ids = sp[name]?.asJsonObject?.get("ids")?.asJsonArray?.map { it.asInt }
                                    ?: listOf(specials[name] ?: error("Token especial sin id: $name"))
                                (if (seenSeq) after else before) += ids
                            }
                        }
                    }
                    before.toIntArray() to after.toIntArray()
                }
                "RobertaProcessing", "BertProcessing" -> {
                    val cls = o["cls"].asJsonArray[1].asInt
                    val sep = o["sep"].asJsonArray[1].asInt
                    intArrayOf(cls) to intArrayOf(sep)
                }
                else -> error("Post-procesador no soportado: $type")
            }
        }
    }
}
