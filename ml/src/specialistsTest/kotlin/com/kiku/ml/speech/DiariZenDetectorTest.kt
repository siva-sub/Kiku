package com.kiku.ml.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.FloatBuffer
import java.util.concurrent.CancellationException

class DiariZenDetectorTest {
    private class Graph(val run: (FloatArray) -> FloatBuffer) : DiariZenDetector.Graph {
        var closes = 0
        override fun logits(pcm: FloatArray) = run(pcm)
        override fun close() { closes++ }
    }

    @Test fun `one lazy graph receives right padded windows and returns raw first-max classes`() {
        val labels = IntArray(799) { it % 16 }
        val scores = FloatArray(799 * 16) { if (it % 16 == labels[it / 16]) -1f else -3f }
        scores[15] = -1f // Tie with class 0; do not smooth or expand individual frames.
        var expected = FloatArray(256_000) { if (it % 2 == 0) 1f else -1f }
        val graph = Graph { pcm ->
            assertArrayEquals(expected.copyOf(256_000), pcm, 0f)
            FloatBuffer.wrap(scores)
        }
        var opens = 0
        val detector = DiariZenDetector(open = { opens++; graph })
        assertEquals(0, opens)
        detector.use {
            assertArrayEquals(labels, it.detect(expected.copyOf()))
            expected = floatArrayOf(-0.5f, 0.125f, 0.25f)
            assertArrayEquals(labels, it.detect(expected.copyOf()))
            expected = FloatArray(0)
            assertArrayEquals(labels, it.detect(expected))
        }
        detector.close()
        assertEquals(1, opens)
        assertEquals(1, graph.closes)
    }

    @Test fun `invalid PCM never opens the graph or prevents a later valid window`() {
        var opens = 0
        val graph = Graph { FloatBuffer.allocate(799 * 16) }
        DiariZenDetector(open = { opens++; graph }).use { detector ->
            assertTrue(detector.detect(FloatArray(256_001) { 0.125f }).isEmpty())
            for (bad in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, -1.01f, 1.01f)) {
                assertTrue(detector.detect(floatArrayOf(0.2f, bad)).isEmpty())
            }
            assertEquals(0, opens)
            assertEquals(799, detector.detect(floatArrayOf(0.2f)).size)
        }
    }

    @Test fun `malformed or nonfinite logits discard all labels and retire the graph once`() {
        val n = 799 * 16
        val bad = listOf(FloatBuffer.allocate(n - 1), FloatBuffer.allocate(n + 1),
            FloatBuffer.allocate(n).put(n - 1, Float.NaN), FloatBuffer.allocate(n).put(0, Float.POSITIVE_INFINITY),
            FloatBuffer.allocate(n).put(128, Float.NEGATIVE_INFINITY))
        for (scores in bad) {
            val graph = Graph { scores }
            var warnings = 0
            DiariZenDetector({ graph }) { warnings++ }.use { detector ->
                repeat(2) { assertTrue(detector.detect(floatArrayOf(0.2f)).isEmpty()) }
                assertEquals(1, graph.closes)
            }
            assertEquals(1, graph.closes)
            assertEquals(1, warnings)
        }
    }

    @Test fun `failed native load is not repeated and cancellation is not swallowed`() {
        var opens = 0
        DiariZenDetector(open = { opens++; throw UnsatisfiedLinkError() }).use { detector ->
            repeat(2) { assertTrue(detector.detect(floatArrayOf(-0.2f)).isEmpty()) }
        }
        assertEquals(1, opens)
        val graph = Graph { throw CancellationException() }
        DiariZenDetector(open = { graph }).use { detector ->
            assertThrows(CancellationException::class.java) { detector.detect(floatArrayOf(0.2f)) }
        }
        assertEquals(1, graph.closes)
    }
}
