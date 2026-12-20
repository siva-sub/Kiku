package com.kiku.pipeline.asr

import com.kiku.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InterruptedTurnTest {
    private val text = "Keep it. Both speak. End."
    private val pieces = listOf(" Keep", " it", ".", " Both", " spe", "ak", ".", " End", ".")
    private val starts = listOf(.1f, 1f, 1.2f, 2.7f, 3.5f, 3.6f, 3.7f, 5.1f, 5.3f)
    private val pcm = FloatArray(112000) { if (it in 40000 until 72000) -1f else .1f }
    private val segment = LiveSegment(SpeechSpan("turn", Stream.THEM, 5000, 117000, 112000), text)
    private val masks = IntArray(799) { if (it in 125 until 225) 5 else 1 }
    private val plan = requireNotNull(DiariZenTurns.from(masks, pcm.size))

    @Test fun `recover exclusive speech around real overlap without inventing or dropping words`() {
        val anchors = RecognitionPieces(pieces, starts)
        val turns = requireNotNull(plan.recover(segment.copy(decoderName = "Regional"), pcm, anchors))
        assertEquals(listOf("Keep it.", "Both speak.", "End."), turns.map { it.text })
        assertEquals(List(3) { "Regional" }, turns.map { it.decoderName })
        assertEquals(listOf(5000L, 45000L, 77000L), turns.map { it.span.startSample })
        assertEquals(listOf(45000L, 77000L, 117000L), turns.map { it.span.endSample })
        assertEquals(listOf(false, true, false), turns.map { it.unresolvedOverlap })
        assertEquals(3, turns.map { it.span.id }.distinct().size)
        assertNull(turns[1].voicedAudio)
        assertTrue(turns.filter { it.anonymousPrimary }.size == 2)
        for (turn in turns.filter { it.anonymousPrimary }) {
            assertTrue(checkNotNull(turn.voicedAudio).all { it > 0 })
        }
        assertEquals(text, turns.joinToString(" ") { it.text })
    }

    @Test fun `reject mismatched missing nonmonotone and nonfinite clocks instead of guessing`() {
        assertNull(plan.recover(segment, pcm, RecognitionPieces(pieces.drop(1), starts)))
        assertNull(plan.recover(segment, pcm, RecognitionPieces(pieces, starts.reversed())))
        assertNull(plan.recover(segment, pcm, RecognitionPieces(pieces, starts.dropLast(1) + Float.NaN)))
        assertNull(plan.recover(segment.copy(text = "new text"), pcm, RecognitionPieces(pieces, starts)))
        assertNull(plan.recover(segment, pcm, RecognitionPieces(pieces, List(9) { 0f })))
    }

    @Test fun `do not replace a real separator on sustained overlapping speech`() {
        val long = requireNotNull(DiariZenTurns.from(IntArray(799) { if (it > 100) 5 else 1 }, pcm.size))
        assertNull(long.recover(segment, pcm, RecognitionPieces(pieces, starts)))
    }
}
