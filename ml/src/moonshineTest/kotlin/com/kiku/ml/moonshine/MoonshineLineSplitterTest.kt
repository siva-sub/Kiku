package com.kiku.ml.moonshine

import org.junit.Assert.assertEquals
import org.junit.Test

class MoonshineLineSplitterTest {

    @Test
    fun splitsOneLineAtUtf8ByteSpans() {
        val text = "Hello there. Yes indeed."
        val bytes = text.toByteArray(Charsets.UTF_8)
        val firstEnd = "Hello there.".toByteArray(Charsets.UTF_8).size
        val secondStart = firstEnd + 1
        val parts = MoonshineLineSplitter.split(
            text = text,
            spans = listOf(
                MoonshineSpan(0, firstEnd, 1.0f, 1.2f, 42L),
                MoonshineSpan(secondStart, bytes.size, 2.2f, 1.0f, 99L)
            ),
            lineStartSeconds = 1.0f,
            lineDurationSeconds = 2.2f
        )
        assertEquals(2, parts.size)
        assertEquals("Hello there.", parts[0].text)
        assertEquals(42L, parts[0].cluster)
        assertEquals("Yes indeed.", parts[1].text)
        assertEquals(99L, parts[1].cluster)
    }

    @Test
    fun fallsBackToWholeLineWhenSpansHaveNoOffsets() {
        val parts = MoonshineLineSplitter.split(
            text = "one speaker",
            spans = listOf(MoonshineSpan(0, 0, 1.0f, 1.0f, 7L)),
            lineStartSeconds = 1.0f,
            lineDurationSeconds = 1.0f
        )
        assertEquals(1, parts.size)
        assertEquals(7L, parts.single().cluster)
        assertEquals("one speaker", parts.single().text)
    }
}
