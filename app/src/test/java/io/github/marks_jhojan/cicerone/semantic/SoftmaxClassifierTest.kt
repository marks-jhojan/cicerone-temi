package io.github.marks_jhojan.cicerone.semantic

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** Valores esperados calculados con train_classifier() de tools/semantic_common.py (numpy float32). */
class SoftmaxClassifierTest {
    @Test fun igualQuePython() {
        val x = floatArrayOf(1f, 0f, 0f, 0.8f, 0.6f, 0f, 0f, 1f, 0f, 0f, 0.6f, 0.8f, 0f, 0f, 1f, 0.6f, 0f, 0.8f)
        val c = SoftmaxClassifier.train(x, intArrayOf(0, 0, 1, 1, 2, 2), classes = 3, dim = 3)
        val w = floatArrayOf(3.80467f, 0.11686f, -3.97559f, -3.89979f, 4.69788f, 0.27925f, 0.09513f, -4.81474f, 3.69633f)
        assertArrayEquals(w, c.w, 2e-3f)
        assertArrayEquals(floatArrayOf(0.20152f, -0.08179f, -0.11973f), c.b, 2e-3f)
        assertArrayEquals(floatArrayOf(0.86317f, 0.13250f, 0.00433f), c.probs(floatArrayOf(0.7f, 0.7f, 0.14f)), 1e-3f)
    }
}
