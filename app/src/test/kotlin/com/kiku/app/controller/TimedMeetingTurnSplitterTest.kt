package com.kiku.app.controller

import com.kiku.app.controller.TimedMeetingTurnSplitter.Attribution
import com.kiku.app.controller.TimedMeetingTurnSplitter.SpeakerWindow
import com.kiku.app.controller.TimedMeetingTurnSplitter.Turn
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.transcript.TimedTranscription
import com.kiku.pipeline.transcript.TimedWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimedMeetingTurnSplitterTest {
    private val first = SpeakerLabel.Local(1)
    private val second = SpeakerLabel.Local(2)

    @Test
    fun `a speaker change splits even without sentence punctuation`() {
        val words = listOf(
            TimedWord("we", 35, 80), TimedWord("could", 90, 200),
            TimedWord("tomorrow", 210, 410), TimedWord("works", 450, 490)
        )
        val turns = split("we could tomorrow works", words, listOf(window(0, 205, first), window(205, 500, second)))

        assertEquals(listOf(Attribution.Speaker(first), Attribution.Speaker(second)), turns.map { it.attribution })
        assertEquals(listOf("we could ", "tomorrow works"), turns.map { it.text })
        assertEquals(listOf(35L to 200L, 210L to 490L), turns.map { it.startMs to it.endMs })
        assertEquals(words, turns.flatMap { it.words })
    }

    @Test
    fun `speaker matching uses the native sample seam before rounding session output`() {
        val offset = 1_607L
        val windows = listOf(SpeakerWindow(offset, 3_207, first), SpeakerWindow(3_207, 4_807, second))
        val words = listOf(TimedWord("My", 0, 100), TimedWord("turn", 100, 200))
        val splitter = TimedMeetingTurnSplitter(windows)
        val turns = requireNotNull(splitter.split(TimedTranscription("My turn", words), offset, 3_200))

        assertEquals(listOf(Attribution.Speaker(first), Attribution.Speaker(second)), turns.map { it.attribution })
        assertEquals(listOf(100L to 200L, 200L to 300L), turns.map { it.startMs to it.endMs })
        assertEquals(words, turns.flatMap { it.words })
    }

    @Test
    fun `simultaneous speech is different from a sequential boundary and a diarization gap`() {
        val words = listOf(
            TimedWord("simultaneous", 10, 50), TimedWord("transition", 70, 130), TimedWord("gap", 180, 210)
        )
        val windows = listOf(window(100, 150, second), window(0, 100, first), window(0, 60, second))
        val turns = split("simultaneous transition gap", words, windows)

        assertEquals(listOf(Attribution.Overlap, Attribution.Unknown), turns.map { it.attribution })
        assertEquals(listOf(words.take(1), words.drop(1)), turns.map { it.words })
        assertEquals(listOf("simultaneous ", "transition gap"), turns.map { it.text })
    }

    @Test
    fun `explicit overlap survives when clustering collapsed two voices`() {
        val words = listOf(TimedWord("first", 0, 60), TimedWord("both", 60, 100), TimedWord("last", 100, 160))
        val windows = listOf(window(0, 160, first))
        val splitter = TimedMeetingTurnSplitter(windows, overlaps = listOf(960L until 1_600L))
        val turns = requireNotNull(splitter.split(TimedTranscription("first both last", words), 0, 3_200))

        assertEquals(
            listOf(Attribution.Speaker(first), Attribution.Overlap, Attribution.Speaker(first)),
            turns.map { it.attribution }
        )
        assertEquals(words, turns.flatMap { it.words })
    }

    @Test
    fun `duplicated windows do not inflate coverage and dominant speakers do not win contested words`() {
        val words = listOf(
            TimedWord("sparse", 0, 100), TimedWord("contested", 100, 200), TimedWord("covered", 200, 300)
        )
        val windows = listOf(
            window(0, 50, first), window(0, 50, first), window(100, 199, first), window(199, 200, second),
            window(230, 280, first), window(200, 265, first)
        )
        val turns = split("sparse contested covered", words, windows)

        assertEquals(listOf(Attribution.Unknown, Attribution.Speaker(first)), turns.map { it.attribution })
        assertEquals(listOf(words.take(2), words.drop(2)), turns.map { it.words })
    }

    @Test
    fun `overlap does not need a mapped voice and coverage just below the threshold stays unknown`() {
        val words = listOf(TimedWord("both", 0, 100), TimedWord("almost", 100, 200), TimedWord("enough", 200, 300))
        val splitter = TimedMeetingTurnSplitter(
            listOf(SpeakerWindow(1_600, 2_879, first), SpeakerWindow(3_200, 4_480, first)),
            overlaps = listOf(0L until 1_600L)
        )
        val turns = requireNotNull(splitter.split(TimedTranscription("both almost enough", words), 0, 4_800))

        assertEquals(
            listOf(Attribution.Overlap, Attribution.Unknown, Attribution.Speaker(first)),
            turns.map { it.attribution }
        )
    }

    @Test
    fun `raw spelling punctuation quotes and whitespace survive without reconstructing from words`() {
        val text = "  Update,\tplease!  “Yes.”  "
        val words = listOf(TimedWord("Update", 20, 90), TimedWord("please", 110, 180), TimedWord("Yes", 220, 300))
        val turns = split(text, words, listOf(window(0, 200, first), window(200, 400, second)))

        assertEquals(listOf("  Update,\tplease!  ", "“Yes.”  "), turns.map { it.text })
        assertEquals(text, turns.joinToString("") { it.text })
        assertEquals(words, turns.flatMap { it.words })
    }

    @Test
    fun `a long gap still breaks sentences for the same speaker`() {
        val words = listOf(
            TimedWord("one", 20, 80), TimedWord("sentence", 90, 120),
            TimedWord("another", 930, 960), TimedWord("starts", 960, 980)
        )
        val turns = split("one sentence another starts", words, listOf(window(0, 1_000, first)))

        assertEquals(listOf("one sentence ", "another starts"), turns.map { it.text })
        assertEquals(List(2) { Attribution.Speaker(first) }, turns.map { it.attribution })
    }

    @Test
    fun `only actual timed words can carry attribution and missing windows remain unknown`() {
        val words = listOf(TimedWord("hello", 0, 80))
        val turns = split("hello", words, listOf(window(0, 80, SpeakerLabel.Unknown)))

        assertEquals(Attribution.Unknown, turns.single().attribution)
        assertEquals(words, turns.single().words)
    }

    @Test
    fun `a word list that cannot safely represent raw text asks the caller to retain its raw path`() {
        val splitter = TimedMeetingTurnSplitter(listOf(window(0, 1_000, first)))
        val results = listOf(
            TimedTranscription("raw transcript", emptyList()),
            TimedTranscription("hello world", listOf(TimedWord("hello", 20, 40))),
            TimedTranscription("we’re here", listOf(TimedWord("we're", 20, 50), TimedWord("here", 60, 80))),
            TimedTranscription("we're", listOf(TimedWord("we", 20, 50), TimedWord("re", 60, 80))),
            TimedTranscription("hello world", listOf(TimedWord("world", 20, 40), TimedWord("hello", 50, 80))),
            TimedTranscription("hello world", listOf(TimedWord("hello", 50, 80), TimedWord("world", 20, 40))),
            TimedTranscription("hello", listOf(TimedWord("hello", 20, 20))),
            TimedTranscription("hello", listOf(TimedWord("hello", 20, 1_001))),
            TimedTranscription("", listOf(TimedWord("hello", 20, 40)))
        )
        for (result in results) {
            assertNull(splitter.split(result, 0, 16_000))
        }
        val valid = TimedTranscription("hello", listOf(TimedWord("hello", 0, 80)))
        assertNull(splitter.split(valid, Long.MAX_VALUE, 16_000))
    }

    private fun split(text: String, words: List<TimedWord>, windows: List<SpeakerWindow>): List<Turn> =
        requireNotNull(TimedMeetingTurnSplitter(windows).split(TimedTranscription(text, words), 0, 16_000))

    private fun window(startMs: Long, endMs: Long, speaker: SpeakerLabel): SpeakerWindow =
        SpeakerWindow(startMs * 16, endMs * 16, speaker)
}
