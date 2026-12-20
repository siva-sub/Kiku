package com.kiku.app.ui.session

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptActionsTest {
    @Test fun `find matches only readable corrected text without case or whitespace surprises`() {
        val corrected = room.copy(correctedText = "A different answer")
        assertEquals(listOf(phone), findTurns(readableTurns(lines), "  PHonE  "))
        assertEquals(listOf(corrected), findTurns(listOf(corrected), "answer"))
        assertTrue(findTurns(listOf(corrected), "laptop").isEmpty())
        assertTrue(findTurns(lines, " ").isEmpty())
    }

    private val room = Utterance("a", "s", Stream.ME, SpeakerLabel.You, "From laptop", startMs = 10, endMs = 50)
    private val phone = room.copy(id = "b", stream = Stream.THEM, speaker = SpeakerLabel.Them, text = "From phone")
    private val hidden = room.copy(id = "c", hiddenByUser = true)
    private val lines = listOf(room, hidden, phone, room.copy(id = "d", text = " "))

    @Test fun `select all targets only readable lines and preserves display order for copying`() {
        val shown = readableTurns(lines)
        val chosen = selectedTurns(shown, setOf("c", "b", "a", "d", "obsolete"))
        assertEquals(listOf(room, phone), chosen)
        assertEquals(setOf("a", "b"), selectAllOrNone(shown, setOf("a")))
        assertTrue(selectAllOrNone(shown, setOf("a", "b")).isEmpty())
        assertEquals("From laptop\nFrom phone", copiedWords(chosen))
    }

    @Test fun `a selection can extend through a range but never resurrect a hidden line`() {
        val last = room.copy(id = "z")
        val shown = readableTurns(lines + last)
        assertEquals(setOf("a", "b", "z"), extendSelection(shown, setOf("a", "z")))
        assertFalse("c" in extendSelection(shown, setOf("a", "c", "z")))
        assertEquals(setOf("z"), extendSelection(shown, setOf("z")))
    }

    @Test fun `explain the stream without assuming who owns the microphone or a network connection`() {
        assertEquals("Microphone", inputLabel(room))
        assertEquals("Phone audio", inputLabel(phone))
        assertEquals(1 to 1, sourceCounts(readableTurns(lines)))
        assertEquals(0 to 0, sourceCounts(emptyList()))
    }
}
