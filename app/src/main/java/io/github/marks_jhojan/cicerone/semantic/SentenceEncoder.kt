package io.github.marks_jhojan.cicerone.semantic

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * Codificador de frases: tokenizador + modelo ONNX + promedio por máscara + normalización L2.
 * Reproduce lo que hace `SentenceTransformer.encode(..., normalize_embeddings=True)` en Python.
 *
 * Hilos: 2 por defecto, para que el trabajo caiga en los dos núcleos Cortex-A72 del RK3399.
 * `OrtSession.run` es seguro entre hilos, pero se usa desde un solo hilo (SemanticBrain).
 */
class SentenceEncoder(modelFile: File, private val tokenizer: UnigramTokenizer, threads: Int = 2) : Closeable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(
        modelFile.absolutePath,
        OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        },
    )
    private val inputNames: Set<String> = session.inputNames
    val outputName: String = session.outputNames.first()

    /** Dimensión del vector (se conoce tras la primera frase). */
    var dim: Int = 0
        private set

    fun tokenize(text: String): IntArray = tokenizer.encode(text, MAX_TOKENS)

    fun encode(text: String): FloatArray = encodeIds(tokenize(text))

    fun encodeIds(ids: IntArray): FloatArray {
        val n = ids.size
        val shape = longArrayOf(1, n.toLong())
        val tensors = ArrayList<OnnxTensor>(3)
        try {
            val inputs = HashMap<String, OnnxTensor>()
            fun add(name: String, values: LongArray) {
                val t = OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)
                tensors += t
                inputs[name] = t
            }
            add(INPUT_IDS, LongArray(n) { ids[it].toLong() })
            if (ATTENTION_MASK in inputNames) add(ATTENTION_MASK, LongArray(n) { 1L })
            if (TOKEN_TYPE_IDS in inputNames) add(TOKEN_TYPE_IDS, LongArray(n))
            session.run(inputs, setOf(outputName)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val v = when (val value = result.get(0).value) {
                    is Array<*> -> when (val first = value[0]) {
                        // [1, n, dim]: vectores por token → promedio (la máscara es toda 1 en una sola frase)
                        is Array<*> -> meanPool(first as Array<FloatArray>)
                        // [1, dim]: el modelo ya trae el pooling
                        is FloatArray -> first.copyOf()
                        else -> error("Salida inesperada del modelo: ${first?.javaClass}")
                    }
                    else -> error("Salida inesperada del modelo: ${value?.javaClass}")
                }
                dim = v.size
                return l2Normalize(v)
            }
        } finally {
            tensors.forEach { it.close() }
        }
    }

    override fun close() {
        session.close()
    }

    companion object {
        const val MAX_TOKENS = 128
        private const val INPUT_IDS = "input_ids"
        private const val ATTENTION_MASK = "attention_mask"
        private const val TOKEN_TYPE_IDS = "token_type_ids"

        fun meanPool(tokens: Array<FloatArray>): FloatArray {
            val d = tokens[0].size
            val out = FloatArray(d)
            for (t in tokens) for (j in 0 until d) out[j] += t[j]
            for (j in 0 until d) out[j] /= tokens.size
            return out
        }

        fun l2Normalize(v: FloatArray): FloatArray {
            var s = 0.0
            for (x in v) s += x * x
            val n = sqrt(s).toFloat().coerceAtLeast(1e-12f)
            for (j in v.indices) v[j] /= n
            return v
        }

        fun dot(a: FloatArray, b: FloatArray, bOffset: Int = 0): Float {
            var s = 0f
            for (j in a.indices) s += a[j] * b[bOffset + j]
            return s
        }
    }
}
