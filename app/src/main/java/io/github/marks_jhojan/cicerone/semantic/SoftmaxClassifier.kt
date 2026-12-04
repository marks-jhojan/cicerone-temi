package io.github.marks_jhojan.cicerone.semantic

import kotlin.math.exp

/**
 * Regresión logística multiclase sobre los vectores de los ejemplos del JSON.
 *
 * Por qué: comparar con «el ejemplo más parecido» confunde temas que comparten palabras (dónde queda
 * embebidos / qué hacen en embebidos). Un clasificador lineal aprende qué dimensiones separan cada
 * intención. En validación cruzada sobre los 186 ejemplos sube de 52 % a 64 % de acierto, y en la prueba
 * de 74 frases deja que el asistente responda solo el 71 % de las preguntas (antes 37 %) con 0 % de
 * falsas aceptaciones (10 nov 2026, tools/calibrate.py).
 *
 * Se entrena EN EL ROBOT al indexar (≈1–3 s, se guarda en caché), así la base JSON sigue siendo editable
 * sin pasar por Python. El algoritmo es idéntico a train_classifier() de tools/semantic_common.py:
 * descenso de gradiente por lotes completos, pesos iniciales en cero, float32.
 */
class SoftmaxClassifier(val classes: Int, val dim: Int, val w: FloatArray, val b: FloatArray) {

    /** Probabilidad de cada intención para un vector normalizado. */
    fun probs(x: FloatArray): FloatArray {
        val z = FloatArray(classes) { c -> SentenceEncoder.dot(x, w, c * dim) + b[c] }
        softmaxInPlace(z)
        return z
    }

    companion object {
        const val LAMBDA = 1e-3f
        const val ETA = 4.0f
        const val ITERS = 300

        /** [x] = n vectores de [dim] seguidos; [y] = clase de cada uno (0 until [classes]). */
        fun train(x: FloatArray, y: IntArray, classes: Int, dim: Int, iters: Int = ITERS): SoftmaxClassifier {
            val n = y.size
            require(n > 0 && x.size == n * dim)
            val w = FloatArray(classes * dim)
            val b = FloatArray(classes)
            val gw = FloatArray(classes * dim)
            val gb = FloatArray(classes)
            val p = FloatArray(classes)
            repeat(iters) {
                gw.fill(0f); gb.fill(0f)
                for (i in 0 until n) {
                    val off = i * dim
                    for (c in 0 until classes) {
                        var s = b[c]
                        val wo = c * dim
                        for (j in 0 until dim) s += w[wo + j] * x[off + j]
                        p[c] = s
                    }
                    softmaxInPlace(p)
                    p[y[i]] -= 1f
                    for (c in 0 until classes) {
                        val g = p[c] / n
                        gb[c] += g
                        val wo = c * dim
                        for (j in 0 until dim) gw[wo + j] += g * x[off + j]
                    }
                }
                for (k in w.indices) w[k] -= ETA * (gw[k] + LAMBDA * w[k])
                for (c in 0 until classes) b[c] -= ETA * gb[c]
            }
            return SoftmaxClassifier(classes, dim, w, b)
        }

        private fun softmaxInPlace(z: FloatArray) {
            var m = Float.NEGATIVE_INFINITY
            for (v in z) if (v > m) m = v
            var s = 0f
            for (i in z.indices) { z[i] = exp(z[i] - m); s += z[i] }
            for (i in z.indices) z[i] /= s
        }
    }
}
