package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The index is what makes a tapped line a seek and a citation a jump, so every boundary is asserted: before the
 * first line, inside a gap, exactly on a boundary, and past the end.
 */
class TranscriptIndexTest {

    private fun utterance(id: String, startMs: Long, endMs: Long, dropped: String? = null) = Utterance(
        id = id,
        sessionId = "s",
        stream = Stream.ME,
        speaker = SpeakerLabel.You,
        text = id,
        startMs = startMs,
        endMs = endMs,
        droppedReason = dropped
    )

    private val lines = listOf(
        utterance("a", 1_000, 3_000),
        utterance("b", 5_000, 7_000),
        utterance("c", 9_000, 12_000)
    )
    private val index = TranscriptIndex(lines)

    @Test
    fun `the active line is the last one that started`() {
        assertEquals("a", index.activeAt(0)?.id)
        assertEquals("a", index.activeAt(1_000)?.id)
        assertEquals("a", index.activeAt(4_999)?.id)
        assertEquals("b", index.activeAt(5_000)?.id)
        assertEquals("c", index.activeAt(60_000)?.id)
    }

    @Test
    fun `a gap keeps the previous line highlighted instead of blanking the view`() {
        assertEquals("a", index.activeAt(4_000)?.id)
        assertEquals("b", index.activeAt(8_000)?.id)
    }

    @Test
    fun `tapping a line seeks to its own start`() {
        assertEquals(5_000L, index.seekTarget("b"))
        assertNull(index.seekTarget("nope"))
    }

    @Test
    fun `an echoed utterance is not a seek target and never becomes active`() {
        val withEcho = TranscriptIndex(lines + utterance("echo", 7_500, 8_000, dropped = "echo of You 0.93"))
        assertEquals("b", withEcho.activeAt(7_600)?.id)
        assertNull(withEcho.seekTarget("echo"))
    }

    @Test
    fun `the citation window is the line plus its neighbours, clamped at the edges`() {
        assertEquals(listOf("a", "b", "c"), index.window("b").map { it.id })
        assertEquals(listOf("a", "b", "c"), index.window("a").map { it.id })
        assertEquals(listOf("b", "c"), index.window("c").map { it.id })
        assertTrue(index.window("nope").isEmpty())
    }

    @Test
    fun `skip forward goes to the next line, skip back restarts then steps`() {
        assertEquals("b", index.nextAfter(3_500)?.id)
        assertEquals("c", index.nextAfter(5_000)?.id)
        assertNull(index.nextAfter(12_000))

        assertEquals("a", index.previousFrom(5_100)?.id) // 0.1 s into b: back means "the line before"
        assertEquals("b", index.previousFrom(6_500)?.id) // 1.5 s into b: back restarts b
        assertEquals("b", index.previousFrom(8_000)?.id) // in the gap after b: restart b, not skip to a
    }

    @Test
    fun `highlights mark exactly one active line and everything behind it as read`() {
        val marks = index.highlights(6_000, selectedId = "c")
        assertEquals(LineHighlight.READ, marks["a"])
        assertEquals(LineHighlight.ACTIVE, marks["b"])
        assertEquals(LineHighlight.SELECTED, marks["c"])
        assertEquals(1, marks.count { it.value == LineHighlight.ACTIVE })
    }

    @Test
    fun `selection wins over active so a citation stays visible while playback moves`() {
        val marks = index.highlights(6_000, selectedId = "b")
        assertEquals(LineHighlight.SELECTED, marks["b"])
        assertEquals(0, marks.count { it.value == LineHighlight.ACTIVE })
    }

    @Test
    fun `an empty transcript has no active line and no duration`() {
        val empty = TranscriptIndex(emptyList())
        assertNull(empty.activeAt(1_000))
        assertEquals(0L, empty.durationMs)
        assertTrue(empty.isEmpty)
    }

    @Test
    fun `duration is the end of the last line`() {
        assertEquals(12_000L, index.durationMs)
    }
}
