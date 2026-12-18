package com.kiku.pipeline.diarize

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The pyannote segmentation head's public contract, from the pinned LiteRT model card:
 * seven powerset classes over three local speakers, 56 frames per one-second chunk.
 */
class PyannotePowersetTest {

    @Test
    fun `the seven powerset classes decode to the documented speaker sets`() {
        assertEquals(emptySet<Int>(), PyannotePowerset.speakersFor(0))
        assertEquals(setOf(0), PyannotePowerset.speakersFor(1))
        assertEquals(setOf(1), PyannotePowerset.speakersFor(2))
        assertEquals(setOf(2), PyannotePowerset.speakersFor(3))
        assertEquals(setOf(0, 1), PyannotePowerset.speakersFor(4))
        assertEquals(setOf(0, 2), PyannotePowerset.speakersFor(5))
        assertEquals(setOf(1, 2), PyannotePowerset.speakersFor(6))
    }

    @Test
    fun `argmax turns posteriors into per-frame active speakers`() {
        val frames = PyannotePowerset.activeFrames(
            floatArrayOf(
                0f, 1f, 0f, 0f, 0f, 0f, 0f, // s1
                0f, 0f, 1f, 0f, 0f, 0f, 0f, // s2
                0f, 0f, 0f, 0f, 1f, 0f, 0f, // s1+s2
                1f, 0f, 0f, 0f, 0f, 0f, 0f // none
            ),
            frameCount = 4
        )
        assertEquals(listOf(setOf(0), setOf(1), setOf(0, 1), emptySet()), frames.map { it.speakers })
    }

    @Test
    fun `contiguous active frames become one turn per local speaker`() {
        val frames = PyannotePowerset.activeFrames(
            floatArrayOf(
                0f, 1f, 0f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f, 0f, 0f
            ),
            frameCount = 4
        )
        val turns = PyannotePowerset.turns(frames, frameDurationMs = PyannotePowerset.FRAME_MS)
        assertEquals(2, turns.size)
        assertEquals(LocalSpeakerTurn(localSpeaker = 0, startMs = 0, endMs = 36), turns[0])
        assertEquals(LocalSpeakerTurn(localSpeaker = 1, startMs = 36, endMs = 71), turns[1])
    }

    @Test
    fun `a single frame is a turn and non-adjacent frames are separate`() {
        val frames = listOf(
            PyannoteFrame(0, setOf(0)),
            PyannoteFrame(1, emptySet()),
            PyannoteFrame(2, setOf(0))
        )
        val turns = PyannotePowerset.turns(frames, frameDurationMs = 10.0)
        assertEquals(
            listOf(
                LocalSpeakerTurn(0, 0, 10),
                LocalSpeakerTurn(0, 20, 30)
            ),
            turns
        )
    }

    @Test
    fun `frames beyond the real audio are not reported`() {
        val frames = PyannotePowerset.activeFrames(
            floatArrayOf(
                0f, 1f, 0f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f, 0f, 0f
            ),
            frameCount = 1
        )
        assertEquals(1, frames.size)
        assertEquals(listOf(LocalSpeakerTurn(0, 0, 18)), PyannotePowerset.turns(frames, 1000.0 / 56))
    }
}
