package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipCheckTest {
    private val first = Utterance("turn", "session", Stream.THEM, SpeakerLabel.Remote(1), "First",
        startMs = 100, endMs = 5000)
    private val next = first.copy(id = "other", startMs = 4200, endMs = 6200)

    @Test fun `only attributed single speech within its own bounds can request an expression`() {
        val rows = listOf(first, next)
        assertTrue(canCheckExpression(rows, "turn", 100, 4200))
        assertFalse(canCheckExpression(rows, "turn", 100, 4201))
        assertFalse(canCheckExpression(rows, "turn", 99, 1999))
        assertFalse(canCheckExpression(rows, "turn", 100, 999))
        assertFalse(canCheckExpression(rows, "absent", 100, 3000))
        assertFalse(canCheckExpression(listOf(first.copy(hiddenByUser = true)), "turn", 100, 3000))
        assertFalse(canCheckExpression(listOf(first.copy(speaker = SpeakerLabel.Overlap)), "turn", 100, 3000))
        assertFalse(canCheckExpression(listOf(first.copy(speaker = SpeakerLabel.Unknown)), "turn", 100, 3000))
    }
}
