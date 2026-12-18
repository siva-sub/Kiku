package com.kiku.app.controller

import com.kiku.app.controller.TimedMeetingTurnSplitter.Attribution
import com.kiku.app.controller.TimedMeetingTurnSplitter.RecoveredFragment
import com.kiku.app.controller.TimedMeetingTurnSplitter.SpeakerWindow
import com.kiku.app.controller.TimedMeetingTurnSplitter.WordObservation
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.transcript.TimedTranscription
import com.kiku.pipeline.transcript.TimedWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimedMeetingTurnRecovery193Test {
    private val a = SpeakerLabel.Remote(1)
    private val b = SpeakerLabel.Remote(2)
    private val offset = 16_000L
    private val splitter = TimedMeetingTurnSplitter(listOf(
        SpeakerWindow(offset, offset + 3_200, a),
        SpeakerWindow(offset + 4_800, offset + 9_600, b)
    ), listOf(offset + 7_680 until offset + 8_000))

    @Test fun preservesExactSiblingClocksAndSurfaceWhileNeverDatingBadWords() {
        val text = "Hi, ‘lost clock’! வணக்கம் 好."
        val words = listOf(
            WordObservation("Hi", 20, 100), WordObservation("lost", 120, 120),
            WordObservation("clock", 130, Long.MAX_VALUE), WordObservation("வணக்கம்", 320, 420),
            WordObservation("好", 460, 550)
        )
        val fragments = requireNotNull(splitter.recoverWords(text, words, offset, 16_000))
        assertEquals(text, fragments.joinToString("") { when (it) {
            is RecoveredFragment.Timed -> it.turn.text
            is RecoveredFragment.Untimed -> it.text
        } })
        assertEquals(RecoveredFragment.Untimed("‘lost clock’! ", 2), fragments[1])
        val timed = fragments.filterIsInstance<RecoveredFragment.Timed>().map { it.turn }
        assertEquals(listOf(Attribution.Speaker(a), Attribution.Speaker(b), Attribution.Overlap), timed.map { it.attribution })
        assertEquals(listOf(TimedWord("Hi", 20, 100), TimedWord("வணக்கம்", 320, 420), TimedWord("好", 460, 550)), timed.flatMap { it.words })
        assertEquals(listOf(1020L to 1100L, 1320L to 1420L, 1460L to 1550L), timed.map { it.startMs to it.endMs })
        val weak = TimedTranscription(text, words.map { TimedWord(it.text, it.startMs, it.endMs) })
        assertNull(splitter.split(weak, offset, 16_000))
        assertNull(splitter.splitSentences(weak, offset, 16_000))
    }

    @Test fun fullTimingRecoveryExactlyEqualsExistingWordPolicy() {
        val text = "  Hi! வணக்கம், 好.  "
        val w = listOf(TimedWord("Hi", 20, 100), TimedWord("வணக்கம்", 320, 420), TimedWord("好", 460, 550))
        val expected = splitter.split(TimedTranscription(text, w), offset, 16_000)
        val observations = w.map { WordObservation(it.text, it.startMs, it.endMs) }
        assertEquals(expected?.map { RecoveredFragment.Timed(it) }, splitter.recoverWords(text, observations, offset, 16_000))
    }

    @Test fun badLexicalLaneAndBackwardTrustedStartsFailClosed() {
        val w = listOf(WordObservation("first", 300, 400), WordObservation("gap", -1, -2), WordObservation("last", 50, 90))
        assertNull(splitter.recoverWords("first gap last", w, offset, 16_000))
        assertNull(splitter.recoverWords("first extra gap last", w, offset, 16_000))
        assertNull(splitter.recoverWords("first gap last", w, Long.MAX_VALUE - 8, 16_000))
        assertNull(splitter.recoverWords("first gap last", w.map { it.copy(endMs = it.startMs) }, offset, 16_000))
        assertNull(splitter.recoverWords("didn't", listOf(WordObservation("didn", 10, 20), WordObservation("t", 30, 40)), offset, 16_000))
    }

    @Test fun unknownAndOverlapAreNotConfidentSpeakerIdsAcrossAnUntimedBreak() {
        val fragments = requireNotNull(splitter.recoverWords("open missing together", listOf(
            WordObservation("open", 205, 220), WordObservation("missing", 225, 225),
            WordObservation("together", 480, 500)
        ), offset, 16_000))
        val (first, middle, last) = fragments
        assertEquals(Attribution.Unknown, (first as RecoveredFragment.Timed).turn.attribution)
        assertEquals(RecoveredFragment.Untimed("missing ", 1), middle)
        assertEquals(Attribution.Overlap, (last as RecoveredFragment.Timed).turn.attribution)
    }

    @Test fun invalidLeadingAndTrailingRowsStayUntimedAroundAnExactSibling() {
        val text = "A, B C."
        val observations = listOf(WordObservation("A", -1, 40), WordObservation("B", 20, 50), WordObservation("C", 100, 101))
        val fragments = requireNotNull(splitter.recoverWords(text, observations, offset, 1601))
        assertEquals(RecoveredFragment.Untimed("A, ", 1), fragments.first())
        assertEquals(RecoveredFragment.Untimed("C.", 1), fragments.last())
        assertEquals(listOf(TimedWord("B", 20, 50)), (fragments[1] as RecoveredFragment.Timed).turn.words)
    }
}
