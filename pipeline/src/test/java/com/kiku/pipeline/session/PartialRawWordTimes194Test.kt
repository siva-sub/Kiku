package com.kiku.pipeline.session

import com.kiku.core.IndexedRawWordTiming
import com.kiku.core.PartialRawWordTimings
import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PartialRawWordTimes194Test {

    private val raw = Utterance(
        id = "u1", sessionId = "s1", stream = Stream.THEM, speaker = SpeakerLabel.Unknown,
        text = "இது \"தமிழ்\" and 漢字 right?  ", cleaned = "This is a separately cleaned line.",
        startMs = 200, endMs = 600
    )
    private val tamil = RawWordTiming("தமிழ்", 3_201, 5_001)
    private val han = RawWordTiming("漢字", 4_513, 4_801)
    private val sparse = PartialRawWordTimings(5, listOf(IndexedRawWordTiming(1, tamil), IndexedRawWordTiming(3, han)))

    @Test
    fun `only the observed ordinals and exact samples round trip without changing either text`() {
        val timed = raw.copy(partialRawWordTimings = sparse)
        val fields = SessionEvent.Heard(timed).withKind()
        assertTrue(fields.containsKey(PARTIAL))
        assertFalse(fields.containsKey(FULL))
        assertEquals(timed, replay(fields))
    }

    @Test
    fun `window edges are inclusive bounds for sample intervals without rounding the stored clocks`() {
        val edges = PartialRawWordTimings(3, listOf(
            IndexedRawWordTiming(0, RawWordTiming("இது", 3_200, 3_201)),
            IndexedRawWordTiming(2, RawWordTiming("and", 9_599, 9_600))
        ))
        val timed = raw.copy(partialRawWordTimings = edges)
        assertEquals(timed, replay(SessionEvent.Heard(timed).withKind()))
    }

    @Test
    fun `very late coarse window bounds do not overflow the sample clock`() {
        val lastMs = Long.MAX_VALUE / 16
        val timings = PartialRawWordTimings(2, listOf(
            IndexedRawWordTiming(0, RawWordTiming("இது", Long.MAX_VALUE - 1, Long.MAX_VALUE))
        ))
        val timed = raw.copy(startMs = lastMs, endMs = lastMs + 1, partialRawWordTimings = timings)
        assertEquals(timed, replay(SessionEvent.Heard(timed).withKind()))
        val afterSampleClock = timed.copy(startMs = lastMs + 1, endMs = lastMs + 2)
        assertFalse(SessionEvent.Heard(afterSampleClock).fields().containsKey(PARTIAL))
    }

    @Test
    fun `a sparse lane is nonempty and incomplete with strictly increasing in-range ordinals and monotonic starts`() {
        val first = IndexedRawWordTiming(0, tamil)
        val second = IndexedRawWordTiming(1, han)
        assertThrows(IllegalArgumentException::class.java) { IndexedRawWordTiming(-1, tamil) }
        for ((count, words) in listOf(
            3 to emptyList(), 1 to listOf(first), 1 to listOf(first, second),
            3 to listOf(first, first), 3 to listOf(second, first), 3 to listOf(second.copy(ordinal = 3)),
            3 to listOf(first.copy(timing = han), second.copy(timing = tamil))
        )) {
            assertThrows(IllegalArgumentException::class.java) { PartialRawWordTimings(count, words) }
        }
    }

    @Test
    fun `malformed or out-of-window sparse metadata drops without discarding raw or cleaned text`() {
        val fields = SessionEvent.Heard(raw).withKind()
        val validWord = encodedWord(1)
        for (bad in listOf(
            "bad payload", listOf("not a count", validWord), listOf("5"), listOf("1", validWord),
            listOf("5", "bad entry"), listOf("5", validWord, "bad entry"),
            listOf("5", encodedWord(-1)), listOf("5", encodedWord(5)), listOf("5", validWord, validWord),
            listOf("5", validWord, encodedWord(0)), listOf("5", encodedWord(1, start = -1)),
            listOf("5", encodedWord(1, end = 3_201)), listOf("5", encodedWord(1, start = 3_199)),
            listOf("5", encodedWord(1, end = 9_601)), listOf("5", encodedWord(1, end = Long.MAX_VALUE)),
            listOf("5", validWord, encodedWord(2, start = 3_200))
        )) {
            assertEquals("Metadata $bad", raw, replay(fields + (PARTIAL to bad)))
        }
    }

    @Test
    fun `legacy records still read and a full clock takes precedence over contradictory partial metadata`() {
        val rawFields = SessionEvent.Heard(raw).withKind()
        val full = raw.copy(rawWordTimings = listOf(tamil, han))
        val fullFields = SessionEvent.Heard(full).withKind()
        val partialFields = SessionEvent.Heard(raw.copy(partialRawWordTimings = sparse)).withKind()
        assertFalse(rawFields.containsKey(PARTIAL))
        assertFalse(fullFields.containsKey(PARTIAL))
        assertEquals(raw, replay(rawFields))
        assertEquals(full, replay(fullFields))
        assertEquals(full, replay(fullFields + (PARTIAL to "malformed")))
        assertEquals(full, replay(fullFields + (PARTIAL to partialFields.getValue(PARTIAL))))
        assertEquals(fullFields, SessionEvent.Heard(full.copy(partialRawWordTimings = sparse)).withKind())
        assertEquals(raw, replay(fullFields + (FULL to "malformed")))
        assertEquals(raw, replay(partialFields + (FULL to "malformed")))
    }

    private fun replay(fields: Map<String, Any?>): Utterance =
        (SessionEvent.from(Json.encodeFlat(fields)) as SessionEvent.Heard).utterance

    private fun encodedWord(ordinal: Int, start: Long = 3_201, end: Long = 5_001): String =
        Json.encodeFlat(mapOf("i" to ordinal, "t" to "தமிழ்", "s" to start, "e" to end))

    private companion object {
        const val FULL = "raw_word_times_16khz_v1"
        const val PARTIAL = "partial_raw_word_times_16khz_v1"
    }
}
