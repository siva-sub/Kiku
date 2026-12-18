package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Streaming pyannote turn stitching must produce exactly the batch decoder's turns no matter where the
 * 1-second chunk boundaries fall, and must close an open turn at the last real frame rather than at the
 * zero-padded end of the final model chunk.
 */
class PyannoteTurnAccumulatorTest {

    @Test
    fun `arbitrary chunk boundaries stitch the same turns as the batch decoder`() {
        val frames = listOf(
            frame(0, 0),
            frame(1, 0, 1),
            frame(2, 1),
            frame(3),
            frame(4),
            frame(5, 2),
            frame(6, 2),
            frame(9, 0),
            frame(10, 0, 2),
            frame(11, 1)
        )
        val batch = PyannotePowerset.turns(frames)
        for (chunkSize in listOf(1, 2, 3, 4, 5, 7, 20)) {
            val accumulator = PyannoteTurnAccumulator()
            frames.chunked(chunkSize).forEach { accumulator.accept(it) }
            assertEquals("chunk size $chunkSize", batch, accumulator.finish())
        }
    }

    @Test
    fun `one model chunk of 56 frames is exactly one second`() {
        val accumulator = PyannoteTurnAccumulator()
        accumulator.accept((0 until PyannotePowerset.FRAMES_PER_CHUNK).map { frame(it, 0) })
        assertEquals(listOf(LocalSpeakerTurn(0, 0, 1_000)), accumulator.finish())
    }

    @Test
    fun `a turn that crosses a chunk boundary is not split`() {
        val accumulator = PyannoteTurnAccumulator(frameDurationMs = 10.0)
        accumulator.accept((0..3).map { frame(it, 0) })
        accumulator.accept((4..9).map { frame(it, 0) })
        assertEquals(listOf(LocalSpeakerTurn(0, 0, 100)), accumulator.finish())
    }

    @Test
    fun `an open turn flushes at the last real frame only`() {
        val accumulator = PyannoteTurnAccumulator(frameDurationMs = 10.0)
        accumulator.accept(listOf(frame(10, 0), frame(11, 0)))
        assertEquals(listOf(LocalSpeakerTurn(0, 100, 120)), accumulator.finish())
    }

    @Test
    fun `overlapping local speakers become one turn each`() {
        val accumulator = PyannoteTurnAccumulator(frameDurationMs = 10.0)
        accumulator.accept(listOf(frame(0, 0, 1), frame(1, 0, 1)))
        assertEquals(
            listOf(LocalSpeakerTurn(0, 0, 20), LocalSpeakerTurn(1, 0, 20)),
            accumulator.finish()
        )
    }

    @Test
    fun `a silent gap closes a turn`() {
        val accumulator = PyannoteTurnAccumulator(frameDurationMs = 10.0)
        accumulator.accept(listOf(frame(0, 0), frame(1, 0)))
        accumulator.accept(listOf(frame(5, 0), frame(6, 0)))
        assertEquals(
            listOf(LocalSpeakerTurn(0, 0, 20), LocalSpeakerTurn(0, 50, 70)),
            accumulator.finish()
        )
    }

    @Test
    fun `duplicate frames from an overlapping read match the batch decoder`() {
        val frames = listOf(frame(0, 0), frame(1, 0), frame(1, 0), frame(2, 0))
        val accumulator = PyannoteTurnAccumulator(frameDurationMs = 10.0)
        accumulator.accept(frames)
        assertEquals(PyannotePowerset.turns(frames, frameDurationMs = 10.0), accumulator.finish())
    }

    @Test
    fun `frames cannot go backwards`() {
        val accumulator = PyannoteTurnAccumulator()
        accumulator.accept(listOf(frame(4, 0)))
        assertThrows(IllegalArgumentException::class.java) {
            accumulator.accept(listOf(frame(3, 0)))
        }
    }

    private fun frame(index: Int, vararg speakers: Int) = PyannoteFrame(index, speakers.toSet())
}
