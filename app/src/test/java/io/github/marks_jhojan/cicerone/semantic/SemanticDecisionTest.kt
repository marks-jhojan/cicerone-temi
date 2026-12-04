package io.github.marks_jhojan.cicerone.semantic

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mismos casos que decide() de tools/semantic_common.py. */
class SemanticDecisionTest {
    private fun d(vararg s: Float) = SemanticBrain.decide(s, 0.55f, 0.03f)

    @Test fun regla() {
        assertEquals(SemanticBrain.Verdict.AMBIGUOUS, d(0.90f, 0.88f, 0.10f).verdict)
        assertEquals(SemanticBrain.Verdict.ACCEPT, d(0.90f, 0.60f, 0.10f).verdict)
        assertEquals(SemanticBrain.Verdict.LOW, d(0.50f, 0.30f, 0.10f).verdict)
        val x = d(0.20f, 0.70f, 0.65f)
        assertEquals(1, x.top); assertEquals(2, x.second); assertEquals(0.70f, x.s1, 1e-6f)
    }
}
