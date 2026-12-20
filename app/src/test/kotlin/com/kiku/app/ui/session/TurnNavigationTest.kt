package com.kiku.app.ui.session

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.input.TextFieldValue
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnNavigationTest {
    private val first = Utterance("a", "s", Stream.ME, SpeakerLabel.You, "One", startMs = 0, endMs = 2000)
    private val second = first.copy(id = "b", text = "Two", startMs = 3000, endMs = 5000)

    @Test fun `moving either way keeps timing but starts a fresh draft without writing unchanged turns`() {
        val edit = TranscriptEditState()
        edit.begin(first)
        edit.timingOpen = true
        edit.finish(first, second) { _, _ -> error("Saved unchanged turn") }
        assertTrue(edit.timingOpen)
        assertEquals(second.id, edit.editingId)
        assertEquals(second.displayText, edit.input.text)
        assertEquals(TurnRange(3000, 5000), edit.originalTime)
        edit.pendingTime = TurnRange(3000, 5200)
        edit.input = TextFieldValue("  Revised  ")

        val saved = mutableListOf<Triple<String, String, TurnRange?>>()
        edit.finish(second, first) { line, text -> saved += Triple(line.id, text, edit.pendingTime) }
        assertEquals(listOf(Triple(second.id, "Revised", TurnRange(3000, 5200))), saved)
        assertTrue(edit.timingOpen)
        assertEquals(first.id, edit.editingId)
        assertEquals(TurnRange(0, 2000), edit.originalTime)
        assertNull(edit.pendingTime)
        assertFalse(edit.changed)
    }

    @Test fun `recreating after save and next keeps the new pending range until explicitly saved`() {
        val edit = TranscriptEditState()
        edit.begin(first)
        edit.timingOpen = true
        edit.pendingTime = TurnRange(50, 2000)
        var saves = 0
        edit.finish(first, second) { _, _ -> saves++ }
        edit.pendingTime = TurnRange(3200, 5000)
        val restored = with(TranscriptEditState.Saver) {
            val saved = with(SaverScope { true }) { requireNotNull(save(edit)) }
            requireNotNull(restore(saved))
        }
        assertEquals(1, saves)
        assertTrue(restored.timingOpen)
        assertEquals(second.id, restored.editingId)
        assertEquals(TurnRange(3200, 5000), restored.pendingTime)
        restored.finish(second, null) { _, _ -> saves++ }
        assertEquals(2, saves)
        assertNull(restored.editingId)
        assertFalse(restored.timingOpen)
    }

    @Test fun `blank stale and duplicate navigation never advance or write edits`() {
        val edit = TranscriptEditState()
        edit.begin(first)
        edit.input = TextFieldValue("  ")
        edit.finish(first, second) { _, _ -> error("Saved blank turn") }
        edit.input = TextFieldValue("Changed")
        edit.finish(first.copy(endMs = 2010), second) { _, _ -> error("Saved stale timing") }
        edit.finish(first.copy(text = "Updated"), second) { _, _ -> error("Saved stale text") }
        assertEquals(first.id, edit.editingId)
        assertEquals("Changed", edit.input.text)
        edit.finish(first, second) { _, _ -> }
        edit.finish(first, null) { _, _ -> error("Saved duplicate tap") }
        assertEquals(second.id, edit.editingId)
        assertFalse(edit.timingOpen)
    }
}
