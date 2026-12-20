package com.kiku.pipeline.asr

import com.kiku.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignedHandoffTest {
    private val live = LiveSegment(SpeechSpan("s", Stream.ME, 8_000L, 88_000L, 80_000), "Yes I can No thanks")
    private val samples = FloatArray(80_000) { if (it < 40_000) .2f else -.4f }
    private val pieces = RecognitionPieces(
        listOf("▁Yes", "▁I", "▁can", "▁No", "▁thanks"), listOf(.25f, .8f, 1.5f, 2.8f, 3.5f)
    )

    @Test fun preserveTheFullDecodeOnAConfirmedSwitch() {
        val pair = checkNotNull(pieces.handoff(live, samples, 40_000))
        assertEquals(listOf("Yes I can", "No thanks"), pair.map { it.text })
        assertEquals(listOf(8_000L, 48_000L), pair.map { it.span.startSample })
        assertEquals(listOf(48_000L, 88_000L), pair.map { it.span.endSample })
        assertTrue(pair.first().voicedAudio!!.all { it == .2f })
        assertTrue(pair.last().voicedAudio!!.all { it == -.4f })
        assertTrue(pair.all { it.anonymousPrimary && it.sourceIndex == null })
    }

    @Test fun mismatchOrUncoveredSideRequiresIndependentReplay() {
        assertNull(pieces.handoff(live.copy(text = "No"), samples, 40_000))
        assertNull(pieces.handoff(live, samples, 64_000))
        assertNull(pieces.handoff(live, samples, 0))
        assertNull(pieces.handoff(live, samples.copyOf(40_000), 20_000))
        assertNull(pieces.copy(seconds = pieces.seconds.reversed()).handoff(live, samples, 40_000))
    }
}
