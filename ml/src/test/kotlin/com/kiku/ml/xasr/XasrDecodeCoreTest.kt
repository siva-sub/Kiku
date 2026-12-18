package com.kiku.ml.xasr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XasrDecodeCoreTest {
    @Test
    fun fewerThanNineRowsNeverTouchTheBackend() {
        for (count in 0..8) {
            val graphs = FakeGraphs()
            val stream = XasrDecodeStream(graphs)

            assertEquals(emptyList<XasrEvent>(), stream.acceptFeatures(rows(0, count)))
            assertThrows(IllegalStateException::class.java) { stream.finish() }
            assertEquals(emptyList<XasrEvent>(), stream.events)
            assertEquals(0, graphs.shapeReads)
            assertTrue(graphs.calls.isEmpty())
            assertTrue(graphs.histories.isEmpty())
            assertTrue(graphs.joinedHistories.isEmpty())
        }
    }

    @Test
    fun copiesInputsAndFlushesOnePaddedWindowOnce() {
        val graphs = FakeGraphs(tokens = { listOf(2) })
        val stream = XasrDecodeStream(graphs)
        val first = rows(0, 4)

        stream.acceptFeatures(first)
        first.forEach { it.fill(-999f) }
        stream.acceptFeatures(rows(4, 34))
        assertTrue(graphs.calls.isEmpty())

        val expected = List(8) { XasrEvent(2, it) }
        assertEquals(expected, stream.finish())
        assertEquals(listOf(Call(0, 15, 0f, -23.02585f, 0f)), graphs.calls)
        val window = checkNotNull(graphs.firstWindowSnapshot)
        assertEquals(45 * 80, window.size)
        for (row in 0..44) {
            for (bin in 0..79) {
                val value = if (row < 38) row + bin / 100f else -23.02585f
                assertEquals(value, window[row * 80 + bin], 0f)
            }
        }
        assertTrue(stream.finish().isEmpty())
        assertEquals(expected, stream.events)
        assertThrows(IllegalStateException::class.java) { stream.acceptFeatures(rows(38, 1)) }
    }

    @Test
    fun flushUsesExactSourceFrameCountAtWindowBoundaries() {
        // A valid full encoder step can still require padding for its right lookahead.
        val cases = mapOf(9 to listOf(1), 40 to listOf(16), 41 to listOf(16, 1), 44 to listOf(16, 2),
            45 to listOf(16, 3), 77 to listOf(16, 16, 3))
        for ((count, validInputs) in cases) {
            val graphs = FakeGraphs(tokens = { listOf(2) })
            val stream = XasrDecodeStream(graphs)
            val eager = stream.acceptFeatures(rows(0, count))
            val flushed = stream.finish()

            assertEquals("FBANK rows: $count", (count - 13) / 32 * 8, eager.size)
            assertEquals(validInputs, graphs.calls.map { it.valid })
            assertEquals(validInputs.indices.map { it * 16 }, graphs.calls.map { it.processed })
            assertEquals(validInputs.indices.map { it * 32f }, graphs.calls.map { it.first })
            assertEquals(List((count - 5) / 4) { XasrEvent(2, it) }, eager + flushed)
            assertEquals(eager + flushed, stream.events)
        }
    }

    @Test
    fun keepsOnlyOneFeatureWindowLiveAndReusesItAcrossChunks() {
        val graphs = FakeGraphs()
        val stream = XasrDecodeStream(graphs)
        repeat(160) { chunk ->
            val first = if (chunk == 0) 0 else 45 + (chunk - 1) * 32
            assertTrue(stream.acceptFeatures(rows(first, if (chunk == 0) 45 else 32)).isEmpty())
            assertEquals(chunk + 1, graphs.calls.size)
            val row = chunk * 32f
            assertEquals(Call(chunk * 16, 16, row, row + 44, chunk.toFloat()), graphs.calls.last())
        }
        assertTrue(graphs.reusedWindow)
        assertTrue(stream.finish().isEmpty())
        assertEquals(3, graphs.calls.last().valid)
        assertEquals(160 * 8 + 2, graphs.joinedHistories.size)
        assertEquals(listOf(-1L to 0L), graphs.histories)
        assertTrue(stream.events.isEmpty())
    }

    @Test
    fun cachesEffectivePredictorHistoryAndEmitsAtMostOneTokenPerFrame() {
        val graphs = FakeGraphs(tokens = { frame ->
            when (frame) {
                1 -> listOf(7, 3)
                2 -> listOf(1)
                4 -> listOf(0, 8)
                8 -> listOf(9)
                else -> listOf(0)
            }
        })
        val stream = XasrDecodeStream(graphs)

        assertEquals(listOf(XasrEvent(3, 1), XasrEvent(1, 2)), stream.acceptFeatures(rows(0, 45)))
        val snapshot = stream.events
        assertEquals(listOf(XasrEvent(9, 8)), stream.finish())
        assertEquals(listOf(XasrEvent(3, 1), XasrEvent(1, 2)), snapshot)
        assertEquals(snapshot + XasrEvent(9, 8), stream.events)
        assertEquals(listOf(-1L to 0L, 0L to 3L, 3L to 1L, 1L to 9L), graphs.histories)
        assertEquals(List(2) { -1L to 0L } + (0L to 3L) + List(6) { 3L to 1L } + (1L to 9L),
            graphs.joinedHistories)
    }

    @Test
    fun interleavedStreamsShareGraphsButNotContextAndResetDropsAllProgress() {
        val graphs = FakeGraphs(tokens = { frame -> if (frame % 8 == 0) listOf(3) else listOf(0) })
        val left = XasrDecodeStream(graphs)
        val right = XasrDecodeStream(graphs)

        left.acceptFeatures(rows(100, 25))
        assertEquals(listOf(XasrEvent(3, 0)), right.acceptFeatures(rows(200, 45)))
        assertEquals(listOf(XasrEvent(3, 0)), left.acceptFeatures(rows(125, 20)))
        left.reset()
        assertTrue(left.events.isEmpty())
        assertEquals(listOf(XasrEvent(3, 8)), right.finish())
        assertEquals(listOf(XasrEvent(3, 0)), left.acceptFeatures(rows(300, 45)))
        assertEquals(listOf(XasrEvent(3, 0), XasrEvent(3, 8)), right.events)
        assertEquals(listOf(200f, 100f, 232f, 300f), graphs.calls.map { it.first })
        assertEquals(listOf(0, 0, 16, 0), graphs.calls.map { it.processed })
        assertEquals(listOf(0f, 0f, 1f, 0f), graphs.calls.map { it.cache })
        assertEquals(listOf(-1L to 0L, 0L to 3L, -1L to 0L, 0L to 3L, 3L to 3L, -1L to 0L, 0L to 3L),
            graphs.histories)
    }

    @Test
    fun rejectsMalformedFeatureBatchesWithoutAcceptingTheirPrefix() {
        val graphs = FakeGraphs(tokens = { listOf(3) })
        val stream = XasrDecodeStream(graphs)

        assertThrows(IllegalArgumentException::class.java) {
            stream.acceptFeatures(rows(0, 45) + arrayOf(FloatArray(79)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            stream.acceptFeatures(arrayOf(FloatArray(80) { Float.NaN }))
        }
        assertTrue(graphs.calls.isEmpty())
        stream.acceptFeatures(rows(50, 9))
        assertEquals(listOf(XasrEvent(3, 0)), stream.finish())
        assertEquals(listOf(Call(0, 1, 50f, -23.02585f, 0f)), graphs.calls)
    }

    @Test
    fun rejectsEncoderLengthShapeAndNonfiniteOutput() {
        val malformed: List<(XasrEncoded) -> XasrEncoded> = listOf(
            { it.copy(valid = 7) },
            { it.copy(frames = Array(7) { FloatArray(512) }) },
            { it.copy(frames = Array(8) { FloatArray(511) }) },
            { it.copy(states = listOf(FloatArray(2))) },
            { it.copy(states = listOf(FloatArray(3), FloatArray(6))) },
            { it.also { output -> output.frames[0][0] = Float.NEGATIVE_INFINITY } }
        )
        for (change in malformed) {
            val graphs = FakeGraphs(encoderOutput = change)
            val stream = XasrDecodeStream(graphs)
            assertThrows(IllegalStateException::class.java) { stream.acceptFeatures(rows(0, 45)) }
            assertTrue(graphs.histories.isEmpty())
            assertTrue(graphs.joinedHistories.isEmpty())
        }
    }

    @Test
    fun rejectsWrongProjectionAndLogitShapeOrNonfiniteValues() {
        val graphs = listOf(
            FakeGraphs(predictorOutput = { FloatArray(513) }),
            FakeGraphs(predictorOutput = { it.also { output -> output[0] = Float.NaN } }),
            FakeGraphs(joinerOutput = { FloatArray(11999) }),
            FakeGraphs(joinerOutput = { it.also { output -> output[1] = Float.POSITIVE_INFINITY } })
        )
        for (graph in graphs) {
            val stream = XasrDecodeStream(graph)
            assertThrows(IllegalStateException::class.java) { stream.acceptFeatures(rows(0, 45)) }
            assertTrue(stream.events.isEmpty())
        }
    }

    private data class Call(val processed: Int, val valid: Int, val first: Float, val last: Float, val cache: Float)

    private class FakeGraphs(
        private val tokens: (Int) -> List<Int> = { listOf(0) },
        private val encoderOutput: (XasrEncoded) -> XasrEncoded = { it },
        private val predictorOutput: (FloatArray) -> FloatArray = { it },
        private val joinerOutput: (FloatArray) -> FloatArray = { it },
    ) : XasrGraphs {
        var shapeReads: Int = 0
        override val stateShapes: List<List<Int>>
            get() {
                shapeReads++
                return listOf(listOf(1, 2), listOf(1, 2, 3))
            }

        val calls: MutableList<Call> = mutableListOf()
        private var firstWindow: FloatArray? = null
        var firstWindowSnapshot: FloatArray? = null
        var reusedWindow: Boolean = true
        val histories: MutableList<Pair<Long, Long>> = mutableListOf()
        val joinedHistories: MutableList<Pair<Long, Long>> = mutableListOf()

        override fun encode(fbanks: FloatArray, processed: Int, valid: Int, states: List<FloatArray>): XasrEncoded {
            if (firstWindow == null) {
                firstWindow = fbanks
                firstWindowSnapshot = fbanks.copyOf()
            } else {
                reusedWindow = reusedWindow && firstWindow === fbanks
            }
            assertEquals(listOf(2, 6), states.map { it.size })
            val cache = states[0][0]
            assertTrue(states[0].all { it == cache })
            assertTrue(states[1].all { it == -cache })
            calls.add(Call(processed, valid, fbanks.first(), fbanks[44 * 80], cache))
            val frames = Array(8) { index -> FloatArray(512).also { it[0] = processed / 2f + index } }
            return encoderOutput(XasrEncoded(frames, (valid + 1) / 2, listOf(
                FloatArray(2) { cache + 1 }, FloatArray(6) { -cache - 1 },
            )))
        }

        override fun predict(history: LongArray): FloatArray {
            assertEquals(2, history.size)
            histories.add(history[0] to history[1])
            return predictorOutput(FloatArray(512).also { it[0] = history[0].toFloat(); it[1] = history[1].toFloat() })
        }

        override fun join(encoder: FloatArray, predictor: FloatArray): FloatArray {
            joinedHistories.add(predictor[0].toLong() to predictor[1].toLong())
            return joinerOutput(FloatArray(12000).also { scores ->
                tokens(encoder[0].toInt()).forEach { scores[it] = 1f }
            })
        }
    }

    private fun rows(start: Int, count: Int): Array<FloatArray> =
        Array(count) { row -> FloatArray(80) { bin -> start + row + bin / 100f } }
}
