package com.kiku.ml.xasr

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScratchCadence162Test {
    @Test
    fun `static shapes use stride two and keep identical carries at both cadences`() {
        for (chunk in listOf(4, 12)) {
            val shape = ScratchCadenceShape162(chunk, VOCAB)
            assertEquals(listOf(1L, chunk.toLong(), 80L), shape.features.dimensions.toList())
            assertEquals(listOf(1L, chunk.toLong() / 2, VOCAB.toLong()), shape.logits.dimensions.toList())
            assertEquals(listOf("conv1_tail", "conv2_tail") + (0..4).flatMap { listOf("h$it", "c$it") },
                shape.carries.map { it.name })
            assertEquals(listOf(320, 1024) + List(10) { 512 }, shape.carries.map { it.elements })
            assertEquals((0..chunk).map { (it + 1) / 2 }, (0..chunk).map(shape::validRows))
        }
        assertThrows(IllegalArgumentException::class.java) { ScratchCadenceShape162(8, VOCAB) }
    }

    @Test
    fun `arbitrary packets emit only on chunk boundaries and finalization slices every tail`() {
        for (chunk in listOf(4, 12)) {
            for (tail in 0 until chunk) {
                val count = 2 * chunk + tail
                val shape = ScratchCadenceShape162(chunk, VOCAB)
                val calls = mutableListOf<Boolean>()
                synthetic(shape, cap = 1, acoustic = { window, carries, retain ->
                    val base = calls.count { it } * chunk
                    assertEquals(base.toFloat(), carries[0][0])
                    for (i in 0 until chunk) {
                        assertEquals(if (base + i < count) (base + i + 1).toFloat() else 0f, window[i * 80])
                    }
                    calls += retain
                    val logits = FloatArray(shape.logits.elements)
                    for (row in 0 until chunk / 2) {
                        logits[row * VOCAB + token(base + 2 * row)] = 1f
                    }
                    ScratchCadence162.AcousticResult(logits, if (retain) shape.zeroCarries().also {
                        it[0][0] = (base + chunk).toFloat()
                    } else null)
                }).use { stream ->
                    val emitted = mutableListOf<Int>()
                    fun observe(frames: List<ScratchGreedy148.Frame>, expectedRows: Int) {
                        assertEquals(expectedRows, frames.size)
                        for (frame in frames) {
                            assertTrue(frame.reachedCap && frame.nextWouldEmit)
                            emitted += frame.ids.single()
                        }
                    }
                    for (i in 0 until count) {
                        assertTrue(stream.push(floatArrayOf()).isEmpty())
                        observe(stream.push(FloatArray(80) { (i + 1).toFloat() }),
                            if ((i + 1) % chunk == 0) chunk / 2 else 0)
                    }
                    observe(stream.finish(), (tail + 1) / 2)
                    assertEquals((0 until count step 2).map(::token), emitted)
                    assertEquals(listOf(true, true) + if (tail == 0) emptyList() else listOf(false), calls)
                    assertThrows(IllegalStateException::class.java) { stream.push(FloatArray(80)) }
                    assertTrue(stream.finish().isEmpty())
                }
            }
        }
    }

    @Test
    fun `large push advances multiple chunks and reset clears both carries and predictor history`() {
        val shape = ScratchCadenceShape162(4, VOCAB)
        val seenCarries = mutableListOf<Float>()
        val seenHistory = mutableListOf<Pair<Int, Int>>()
        var releases = 0
        val stream = synthetic(shape, acoustic = { _, carries, _ ->
            seenCarries += carries[0][0]
            val logits = FloatArray(shape.logits.elements).also { it[1] = 1f }
            ScratchCadence162.AcousticResult(logits, shape.zeroCarries().also { it[0][0] = carries[0][0] + 1f })
        }, predict = { older, newer ->
            seenHistory += older to newer
            FloatArray(VOCAB)
        }, release = { releases++ })
        stream.use {
            val frames = it.push(FloatArray(9 * 80) { 5f })
            assertEquals(listOf(listOf(1, 1, 1, 1), emptyList(), listOf(1, 1, 1, 1), emptyList()),
                frames.map { frame -> frame.ids.toList() })
            assertFalse(frames[1].reachedCap)
            assertEquals(listOf(0f, 1f), seenCarries)
            assertEquals(1, seenHistory.count { history -> history == VOCAB to VOCAB })
            it.reset()
            assertTrue(it.finish().isEmpty())
            it.reset()
            assertEquals(2, it.push(FloatArray(4 * 80) { 7f }).size)
            assertEquals(listOf(0f, 1f, 0f), seenCarries)
            assertEquals(2, seenHistory.count { history -> history == VOCAB to VOCAB })
        }
        stream.close()
        assertEquals(1, releases)
        assertThrows(IllegalStateException::class.java) { stream.push(floatArrayOf()) }
        assertThrows(IllegalStateException::class.java) { stream.finish() }
        assertThrows(IllegalStateException::class.java) { stream.reset() }
    }

    @Test
    fun `invalid features do not enter the graph and inference failure requires reset`() {
        val shape = ScratchCadenceShape162(4, VOCAB)
        var calls = 0
        synthetic(shape, acoustic = { _, _, _ ->
            calls++
            val logits = FloatArray(shape.logits.elements)
            if (calls == 1) logits[0] = Float.NaN
            ScratchCadence162.AcousticResult(logits, shape.zeroCarries())
        }).use {
            assertThrows(IllegalArgumentException::class.java) { it.push(floatArrayOf(1f)) }
            assertThrows(IllegalArgumentException::class.java) { it.push(FloatArray(80) { Float.POSITIVE_INFINITY }) }
            assertEquals(0, calls)
            assertThrows(IllegalStateException::class.java) { it.push(FloatArray(4 * 80) { 1f }) }
            assertThrows(IllegalStateException::class.java) { it.finish() }
            it.reset()
            assertEquals(2, it.push(FloatArray(4 * 80) { 1f }).size)
            assertTrue(it.finish().isEmpty())
            assertEquals(2, calls)
        }
    }

    @Test
    fun `unapproved graph metadata and cadence options fail before opening native sessions`() {
        val arbitrary = ScratchRnnt148.GraphPin(File("missing-r162-test-graph"), 17L, "a".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { ScratchCadence162.open(arbitrary, arbitrary, chunk = 4) }
        assertThrows(IllegalArgumentException::class.java) { ScratchCadence162.open(arbitrary, arbitrary, chunk = 12) }
        assertThrows(IllegalArgumentException::class.java) { ScratchCadence162.open(arbitrary, arbitrary, chunk = 8) }
        assertThrows(IllegalArgumentException::class.java) { ScratchCadence162.open(arbitrary, arbitrary, chunk = 4, cap = 0) }
        assertThrows(IllegalArgumentException::class.java) { ScratchCadence162.open(arbitrary, arbitrary, chunk = 4, cap = 9) }
    }

    private fun synthetic(
        shape: ScratchCadenceShape162,
        cap: Int = 4,
        acoustic: ScratchCadence162.Acoustic,
        predict: (Int, Int) -> FloatArray = { _, _ -> FloatArray(VOCAB) },
        release: () -> Unit = {},
    ): ScratchCadence162 = ScratchCadence162(shape, acoustic, ScratchGreedy148(VOCAB, cap, predict), release)

    private fun token(anchor: Int): Int = 1 + anchor / 2 % (VOCAB - 1)

    private companion object {
        const val VOCAB = 7
    }
}
