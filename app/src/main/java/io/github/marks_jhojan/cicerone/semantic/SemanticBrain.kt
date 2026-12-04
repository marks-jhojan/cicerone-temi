package io.github.marks_jhojan.cicerone.semantic

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.marks_jhojan.cicerone.content.Content
import com.google.gson.JsonParser
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Asistente semántico 100 % local: compara la pregunta con los ejemplos del JSON por significado.
 *
 * Ciclo de vida (mismo patrón que VoskModelStore, corregido el 5 nov):
 *   [load] pasa a PREPARING de forma SÍNCRONA, así dos llamadas seguidas no cargan dos veces.
 *   En un hilo propio: copia el modelo ONNX de assets a almacenamiento interno (1.ª vez o si cambia),
 *   carga el tokenizador y el modelo, y calcula los vectores de los ejemplos (o los lee de la caché).
 *
 * Las intenciones y las preguntas frecuentes vienen del paquete de contenido activo ([Content.pack]);
 * el modelo ONNX y el tokenizador, de assets/semantic (los descarga Gradle, no viven en Git).
 */
class SemanticBrain(context: Context) {

    enum class State { IDLE, NO_MODEL, PREPARING, INDEXING, READY, ERROR }

    enum class Verdict { ACCEPT, AMBIGUOUS, LOW }

    data class Result(
        val question: String,
        val normalized: String,
        val verdict: Verdict,
        val top: KnowledgeBase.Intent,
        val s1: Float,
        val second: KnowledgeBase.Intent?,
        val s2: Float,
        val millis: Long,
        /** Pregunta frecuente más parecida; null si el paquete no trae preguntas frecuentes. */
        val faq: FaqBase.Match? = null,
    ) {
        fun summary(): String = "«$normalized» → ${verdict.name.lowercase()} ${top.id} p=%.2f / %s p=%.2f · %d ms"
            .format(s1, second?.id ?: "-", s2, millis) + (faq?.let { " · ${it.summary()}" } ?: "")
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "semantic").apply { priority = Thread.NORM_PRIORITY - 1 } }

    @Volatile var state: State = State.IDLE
        private set
    @Volatile var detail: String = ""
        private set
    @Volatile var lastResult: Result? = null
        private set
    @Volatile var loadMillis: Long = 0
        private set

    /** Base cargada (rápido, en el constructor): la usa también la caché de voz. */
    val kb: KnowledgeBase
    val kbSource: String
    private val kbBytes: ByteArray
    /** Error al leer la base JSON (se muestra en Diagnóstico en vez de quedar tapado). */
    private var kbError: String? = null

    /** Preguntas frecuentes del paquete activo (más las de `core`). */
    val faq: FaqBase
    private val faqBytes: ByteArray
    private var faqVecs = FloatArray(0)
    private var faqEntryItem = IntArray(0)

    private var encoder: SentenceEncoder? = null
    private var classifier: SoftmaxClassifier? = null
    private var index = FloatArray(0)
    private var labels = IntArray(0)
    private var dim = 0
    var exampleCount = 0
        private set

    init {
        val pack = Content.pack
        kbSource = pack?.let { "paquete ${it.meta.id} v${it.meta.version}" } ?: "sin paquete"
        val facts = pack?.facts?.keys.orEmpty()
        val zones = pack?.map?.destinations?.map { it.zoneId }?.toSet().orEmpty()
        val topics = pack?.topics?.map { it.id }?.toSet().orEmpty()
        kbBytes = (pack?.intentsJson ?: "{}").toByteArray(Charsets.UTF_8)
        kb = runCatching {
            KnowledgeBase.parse(
                String(kbBytes, Charsets.UTF_8), facts, zones, topics,
            )
        }.getOrElse { e ->
            Log.e(TAG, "No se pudieron leer las intenciones ($kbSource)", e)
            kbError = "${e.javaClass.simpleName}: ${e.message}"
            detail = "Intenciones ilegibles: $kbError"
            KnowledgeBase.parse("{}", emptySet(), emptySet(), emptySet())
        }
        if (kb.warnings.isNotEmpty()) Log.w(TAG, "Intenciones: ${kb.warnings.joinToString("; ")}")

        faqBytes = (pack?.faqJson ?: "{}").toByteArray(Charsets.UTF_8)
        faq = runCatching { FaqBase.parse(String(faqBytes, Charsets.UTF_8), facts, zones, topics) }.getOrElse { e ->
            Log.e(TAG, "No se pudieron leer las preguntas frecuentes", e)
            FaqBase.parse("{}", emptySet())
        }
        if (faq.warnings.isNotEmpty()) Log.w(TAG, "Preguntas frecuentes: ${faq.warnings.joinToString("; ")}")
    }

    val isReady: Boolean get() = state == State.READY

    fun load(onChange: (() -> Unit)? = null) {
        synchronized(this) {
            if (state == State.PREPARING || state == State.INDEXING || state == State.READY) return
            state = State.PREPARING
            detail = "Preparando el modelo…"
        }
        val notify = { onChange?.let { cb -> main.post { cb() } } }
        notify()
        worker.execute {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val info = runCatching { readModelInfo() }.getOrNull()
                if (info == null || !assetExists("$DIR/$MODEL_FILE") || !assetExists("$DIR/$TOKENIZER_FILE")) {
                    state = State.NO_MODEL
                    detail = "Sin modelo en assets/semantic (correr tools/export_model.py)"
                    return@execute
                }
                check(kb.intents.isNotEmpty()) {
                    kbError?.let { "base JSON ilegible: $it" } ?: "la base JSON no tiene intenciones válidas"
                }
                val modelFile = installModel(info)
                val tok = app.assets.open("$DIR/$TOKENIZER_FILE").use { UnigramTokenizer.load(it) }
                val enc = SentenceEncoder(modelFile, tok)
                encoder = enc
                state = State.INDEXING
                detail = "Calculando vectores de la base…"
                notify()
                buildIndex(enc, info.sha256)
                buildFaqIndex(enc, info.sha256)
                loadMillis = SystemClock.elapsedRealtime() - t0
                state = State.READY
                detail = "Listo: ${kb.intents.size} intenciones, $exampleCount ejemplos, " +
                    "${faq.items.size} preguntas frecuentes (${loadMillis / 1000.0} s)"
                Log.i(TAG, detail)
            } catch (t: Throwable) {
                Log.e(TAG, "No se pudo cargar el asistente semántico", t)
                encoder?.close()
                encoder = null
                state = State.ERROR
                detail = "Error: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                notify()
            }
        }
    }

    /** Clasifica una pregunta. Bloquea ~decenas de ms: llamar fuera del hilo principal. null si no está listo. */
    fun classify(question: String): Result? {
        val enc = encoder ?: return null
        val clf = classifier ?: return null
        if (state != State.READY || kb.intents.isEmpty()) return null
        val norm = TextNormalizer.normalize(question)
        if (norm.isEmpty()) return null
        val t0 = SystemClock.elapsedRealtime()
        val q = synchronized(enc) { enc.encode(norm) }
        // Probabilidad de cada intención (regresión logística entrenada con los ejemplos del JSON)
        val d = decide(clf.probs(q), kb.tau, kb.delta)
        // Pregunta frecuente más parecida, con el mismo vector (no se vuelve a codificar)
        val faqMatch = if (faqEntryItem.isNotEmpty() && dim > 0) {
            val cos = FloatArray(faqEntryItem.size) { e -> SentenceEncoder.dot(q, faqVecs, e * dim) }
            faq.match(cos, faqEntryItem, norm)
        } else null
        val r = Result(
            question, norm, d.verdict, kb.intents[d.top], d.s1, d.second?.let { kb.intents[it] }, d.s2,
            SystemClock.elapsedRealtime() - t0, faqMatch,
        )
        lastResult = r
        Log.i(TAG, r.summary())
        return r
    }

    /**
     * Autoprueba en el dispositivo: compara tokens y vectores con los que calculó Python
     * (assets/semantic/golden.json). Devuelve un texto para Diagnóstico.
     */
    fun selfTest(): String {
        val enc = encoder ?: return "El modelo no está cargado (${state.name})."
        val golden = runCatching {
            app.assets.open("$DIR/$GOLDEN_FILE").use { JsonParser.parseReader(it.reader()).asJsonArray }
        }.getOrElse { return "Falta $GOLDEN_FILE en assets." }
        var tokOk = 0
        var minCos = 1f
        var sumCos = 0f
        var worst = ""
        val t0 = SystemClock.elapsedRealtime()
        for (g in golden) {
            val o = g.asJsonObject
            val text = o["texto"].asString
            val ids = o["ids"].asJsonArray.map { it.asInt }.toIntArray()
            val expected = o["vector"].asJsonArray.map { it.asFloat }.toFloatArray()
            val mine = synchronized(enc) { enc.tokenize(text) }
            if (mine.contentEquals(ids)) tokOk++
            val v = synchronized(enc) { enc.encodeIds(ids) }
            val c = SentenceEncoder.dot(v, expected)
            sumCos += c
            if (c < minCos) { minCos = c; worst = text }
        }
        val ms = (SystemClock.elapsedRealtime() - t0) / golden.size().coerceAtLeast(1)
        val meanCos = sumCos / golden.size().coerceAtLeast(1)
        // Los tokens deben ser idénticos. Los vectores INT8 varían un poco entre versiones de ONNX Runtime
        // (la cuantización de activaciones es dinámica): en el emulador 10 nov, medio ≈0,99 y mínimo 0,983.
        // FP32 frente a INT8 llega a 0,974 sin cambiar el acierto, así que el mínimo aceptable es 0,97.
        val ok = tokOk == golden.size() && meanCos >= 0.99f && minCos >= 0.97f
        return (if (ok) "✅ " else "❌ ") +
            "tokens $tokOk/${golden.size()} iguales · coseno medio %.4f, mínimo %.4f".format(meanCos, minCos) +
            (if (minCos < 0.97f) " («$worst»)" else "") + " · $ms ms por frase"
    }

    // ---------------- Carga ----------------

    private data class ModelInfo(val sha256: String, val bytes: Long)

    private fun readModelInfo(): ModelInfo {
        val o = app.assets.open("$DIR/$INFO_FILE").use { JsonParser.parseReader(it.reader()).asJsonObject }
        return ModelInfo(o["sha256"].asString, o["bytes"].asLong)
    }

    private fun assetExists(path: String): Boolean = try {
        app.assets.open(path).close(); true
    } catch (_: FileNotFoundException) { false }

    /** Copia el modelo (~120 MB) a almacenamiento interno: ONNX Runtime lo abre por ruta, sin cargarlo al heap. */
    private fun installModel(info: ModelInfo): File {
        val dir = File(app.noBackupFilesDir, DIR).apply { mkdirs() }
        val target = File(dir, MODEL_FILE)
        val stamp = File(dir, "$MODEL_FILE.installed")
        val want = "${info.sha256}|${info.bytes}"
        if (target.length() == info.bytes && stamp.isFile && stamp.readText() == want) return target
        detail = "Copiando el modelo (${info.bytes / 1_000_000} MB)…"
        val tmp = File(dir, "$MODEL_FILE.tmp")
        app.assets.open("$DIR/$MODEL_FILE").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        check(tmp.length() == info.bytes) { "Copia incompleta del modelo: ${tmp.length()} de ${info.bytes} bytes" }
        target.delete()
        check(tmp.renameTo(target)) { "No se pudo instalar el modelo" }
        stamp.writeText(want)
        return target
    }

    /** Vectores de todos los ejemplos; se guardan en caché según el JSON, el modelo y la normalización. */
    private fun buildIndex(enc: SentenceEncoder, modelSha: String) {
        val examples = ArrayList<String>()
        val labs = ArrayList<Int>()
        kb.intents.forEachIndexed { i, intent ->
            intent.examples.map { TextNormalizer.normalize(it) }.filter { it.isNotEmpty() }.distinct().forEach {
                examples += it; labs += i
            }
        }
        labels = labs.toIntArray()
        exampleCount = examples.size
        val key = sha256Hex(kbBytes + "|$modelSha|n${TextNormalizer.VERSION}".toByteArray())
        val dir = File(app.filesDir, DIR).apply { mkdirs() }
        val cache = File(dir, "index-${key.take(16)}.bin")
        if (cache.isFile && readIndex(cache, examples.size)) {
            Log.i(TAG, "Vectores y clasificador leídos de la caché (${examples.size})")
            return
        }
        dir.listFiles()?.filter { it.name.startsWith("index-") }?.forEach { it.delete() }
        var vecs = FloatArray(0)
        examples.forEachIndexed { i, text ->
            val v = synchronized(enc) { enc.encode(text) }
            if (i == 0) { dim = v.size; vecs = FloatArray(examples.size * dim) }
            System.arraycopy(v, 0, vecs, i * dim, dim)
            if (i % 20 == 0) detail = "Calculando vectores de la base… ${i + 1}/${examples.size}"
        }
        index = vecs
        detail = "Entrenando el clasificador…"
        val t0 = SystemClock.elapsedRealtime()
        classifier = SoftmaxClassifier.train(index, labels, kb.intents.size, dim)
        Log.i(TAG, "Clasificador entrenado en ${SystemClock.elapsedRealtime() - t0} ms")
        writeIndex(cache)
    }

    /** Vectores de las preguntas frecuentes (pregunta + variantes), con su propia caché. */
    private fun buildFaqIndex(enc: SentenceEncoder, modelSha: String) {
        val texts = ArrayList<String>()
        val owner = ArrayList<Int>()
        faq.items.forEachIndexed { k, item -> item.texts.forEach { texts += it; owner += k } }
        if (texts.isEmpty()) return
        val key = sha256Hex(faqBytes + "|$modelSha|n${TextNormalizer.VERSION}".toByteArray())
        val dir = File(app.filesDir, DIR).apply { mkdirs() }
        val cache = File(dir, "faq-${key.take(16)}.bin")
        val cached = runCatching {
            DataInputStream(cache.inputStream().buffered()).use { inp ->
                require(inp.readInt() == FAQ_MAGIC)
                val n = inp.readInt()
                val d = inp.readInt()
                require(n == texts.size && d == dim)
                FloatArray(n * d) { inp.readFloat() }
            }
        }.getOrNull()
        if (cached != null) {
            faqVecs = cached
            faqEntryItem = owner.toIntArray()
            Log.i(TAG, "Vectores de preguntas frecuentes leídos de la caché (${texts.size})")
            return
        }
        dir.listFiles()?.filter { it.name.startsWith("faq-") }?.forEach { it.delete() }
        val vecs = FloatArray(texts.size * dim)
        texts.forEachIndexed { i, text ->
            val v = synchronized(enc) { enc.encode(text) }
            System.arraycopy(v, 0, vecs, i * dim, dim)
            if (i % 20 == 0) detail = "Calculando vectores de las preguntas frecuentes… ${i + 1}/${texts.size}"
        }
        faqVecs = vecs
        faqEntryItem = owner.toIntArray()
        runCatching {
            DataOutputStream(cache.outputStream().buffered()).use { out ->
                out.writeInt(FAQ_MAGIC); out.writeInt(texts.size); out.writeInt(dim)
                for (x in vecs) out.writeFloat(x)
            }
        }.onFailure { Log.w(TAG, "No se pudo guardar la caché de preguntas frecuentes", it) }
    }

    private fun readIndex(f: File, count: Int): Boolean = runCatching {
        DataInputStream(f.inputStream().buffered()).use { inp ->
            require(inp.readInt() == CACHE_MAGIC)
            val n = inp.readInt()
            val d = inp.readInt()
            require(n == count && d > 0)
            val v = FloatArray(n * d) { inp.readFloat() }
            val k = inp.readInt()
            require(k == kb.intents.size)
            val w = FloatArray(k * d) { inp.readFloat() }
            val bias = FloatArray(k) { inp.readFloat() }
            dim = d; index = v
            classifier = SoftmaxClassifier(k, d, w, bias)
        }
        true
    }.getOrDefault(false)

    private fun writeIndex(f: File) {
        runCatching {
            DataOutputStream(f.outputStream().buffered()).use { out ->
                val clf = classifier ?: error("sin clasificador")
                out.writeInt(CACHE_MAGIC); out.writeInt(labels.size); out.writeInt(dim)
                for (x in index) out.writeFloat(x)
                out.writeInt(clf.classes)
                for (x in clf.w) out.writeFloat(x)
                for (x in clf.b) out.writeFloat(x)
            }
        }.onFailure { Log.w(TAG, "No se pudo guardar la caché de vectores", it) }
    }

    companion object {
        private const val TAG = "CiceroneSemantic"
        const val DIR = "semantic"
        private const val FAQ_MAGIC = 0x52464131 // "RFA1": vectores de preguntas frecuentes
        private const val MODEL_FILE = "model.onnx"
        private const val TOKENIZER_FILE = "tokenizer.json"
        private const val INFO_FILE = "model_info.json"
        private const val GOLDEN_FILE = "golden.json"
        private const val CACHE_MAGIC = 0x524C5332 // "RLS2": vectores + clasificador

        data class Decision(val verdict: Verdict, val top: Int, val s1: Float, val second: Int?, val s2: Float)

        /**
         * Regla de decisión (igual que decide() en tools/semantic_common.py).
         * [bestPerIntent] = probabilidad de cada intención. s2 = la de la segunda intención.
         *   s1 < tau → LOW · s1 − s2 < delta → AMBIGUOUS · si no → ACCEPT
         */
        fun decide(bestPerIntent: FloatArray, tau: Float, delta: Float): Decision {
            var top = 0
            for (i in bestPerIntent.indices) if (bestPerIntent[i] > bestPerIntent[top]) top = i
            var second: Int? = null
            for (i in bestPerIntent.indices) {
                if (i == top) continue
                if (second == null || bestPerIntent[i] > bestPerIntent[second]) second = i
            }
            val s1 = bestPerIntent[top]
            val s2 = second?.let { bestPerIntent[it] } ?: -1f
            val verdict = when {
                s1 < tau -> Verdict.LOW
                s1 - s2 < delta -> Verdict.AMBIGUOUS
                else -> Verdict.ACCEPT
            }
            return Decision(verdict, top, s1, second, s2)
        }

        private fun sha256Hex(b: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
