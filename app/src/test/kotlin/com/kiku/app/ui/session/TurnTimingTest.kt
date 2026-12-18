package com.kiku.app.ui.session

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTimingTest {
    @Test fun `links nested and crossing intervals and keeps touching neighbors separate`() {
        fun row(id: String, start: Long, end: Long) = Utterance(id, "s", Stream.THEM,
            SpeakerLabel.Remote(2), id, startMs = start, endMs = end)
        val lines = listOf(row("a", 0, 3500), row("b", 150, 500), row("c", 800, 3600),
            row("d", 3600, 3900), row("e", 3700, 4000).copy(hiddenByUser = true))
        assertEquals(setOf("a", "b", "c"), intersectingTurns(lines))
    }

    @Test fun `new speech starts at cursor and respects actual end even for a short recording`() {
        assertEquals(TurnRange(1000, 4000), TurnRange.at(1000, 8000))
        assertEquals(TurnRange(5000, 8000), TurnRange.at(8000, 8000))
        assertEquals(TurnRange(0, 71), TurnRange.at(10, 71))
    }

    @Test fun `drag both ends without crossing or jumping to a different clock`() {
        val range = TurnRange(1100, 2800)
        assertEquals(TurnRange(2700, 2800), range.edge(true, 6000, 9000))
        assertEquals(TurnRange(1100, 1200), range.edge(false, -60, 9000))
        assertEquals(TurnRange(0, 2800), range.edge(true, -5, 9000))
        assertEquals(TurnRange(1100, 9000), range.edge(false, 22000, 9000))
        assertEquals(TurnRange(0, 1700), range.move(-7200, 9000))
        assertEquals(TurnRange(7300, 9000), range.move(7800, 9000))
    }

    @Test fun `long session viewport stays local and preview includes a second either side`() {
        val near = TurnRange(3_601_090, 3_604_000)
        val window = near.window(9_000_000)
        assertTrue(window.length in 8_000..30_000)
        assertTrue(window.start < near.start && window.end > near.end)
        assertEquals(TurnRange(3_600_090, 3_605_000), near.preview(9_000_000))
        assertEquals(TurnRange(0, 8000), TurnRange(0, 7900).preview(8000))
    }

    @Test fun `excludes self and hidden speech and never counts touching edges as overlaps`() {
        fun turn(id: String, start: Long, end: Long) = Utterance(id, "s", Stream.THEM,
            SpeakerLabel.Remote(2), id, startMs = start, endMs = end)
        val lines = listOf(turn("a", 0, 1100), turn("b", 1000, 2400), turn("c", 2400, 4500),
            turn("d", 2600, 3000).copy(hiddenByUser = true), turn("e", 4500, 5400))
        val scope = neighbors(lines, "b", TurnRange(1100, 2700))
        assertEquals("a", scope.previous?.id)
        assertEquals("e", scope.next?.id)
        assertEquals(listOf("c"), scope.overlaps.map { it.id })
    }
}
