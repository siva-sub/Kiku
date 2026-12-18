package com.kiku.pipeline.diarize

import com.kiku.core.SpeakerLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalOverlapActivityTest {
    @Test fun `adjacency and duplicates on the same slot never imply multiple active speakers`() {
        val spans = listOf(LocalSpeakerTurn(0, 0, 20), LocalSpeakerTurn(0, 4, 18), LocalSpeakerTurn(1, 20, 90))
        assertEquals(emptyList<SpeakerSpan>(), LocalOverlapActivity.spans(spans))
    }

    @Test fun `embedding picks only exclusive activity and does not invent a fallback in full overlap`() {
        val spans = listOf(SpeakerSpan(10, 20, SpeakerLabel.Overlap), SpeakerSpan(30, 60, SpeakerLabel.Overlap))
        assertEquals(0L until 10L, LocalOverlapActivity.exclusive(0, 64, spans))
        assertEquals(60L until 75L, LocalOverlapActivity.exclusive(0, 75, spans))
        assertEquals(true, LocalOverlapActivity.exclusive(15, 20, spans).isEmpty())
        assertEquals(20L until 30L, LocalOverlapActivity.exclusive(20, 30, spans))
    }

    @Test fun `short and contiguous local overlap survives despite changes in contributing slots`() {
        val spans = listOf(LocalSpeakerTurn(0, 30, 60), LocalSpeakerTurn(1, 35, 50), LocalSpeakerTurn(2, 50, 70),
            LocalSpeakerTurn(1, 65, 76), LocalSpeakerTurn(0, 90, 90))
        assertEquals(listOf(SpeakerSpan(35, 60, SpeakerLabel.Overlap), SpeakerSpan(65, 70, SpeakerLabel.Overlap)),
            LocalOverlapActivity.spans(spans.reversed()))
    }
}
