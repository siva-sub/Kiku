package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.pipeline.asr.DiarizedLiveSegment
import com.kiku.pipeline.asr.DiarizingLiveEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonshineSegmentPassTest {

    @Test
    fun translatesRelativeLinesToAbsoluteSpans() = runBlocking {
        val engine = FakeEngine()
        val partials = mutableListOf<String>()
        val pass = MoonshineSegmentPass("s1", Stream.THEM, engine) { _, _, text -> partials += text }
        pass.start()
        val first = pass.accept(FloatArray(16_000), startSample = 32_000)
        assertTrue("the first line is not complete yet", first.isEmpty())
        assertTrue(partials.isNotEmpty())

        val completed = pass.accept(FloatArray(16_000), startSample = 48_000)
        assertEquals(1, completed.size)
        val segment = completed.single()
        assertEquals(32_000L + 16_000L, segment.span.startSample)
        assertEquals(32_000L + 24_000L, segment.span.endSample)
        assertEquals(Stream.THEM, segment.span.stream)
        org.junit.Assert.assertEquals(1L, segment.cluster)
        assertEquals("hello", segment.text)
        assertEquals("s1/them/moonshine-1", segment.span.id)
    }

    @Test
    fun finishDrainsFinalLines() = runBlocking {
        val engine = FakeEngine(final = true)
        val pass = MoonshineSegmentPass("s2", Stream.THEM, engine)
        pass.start()
        pass.accept(FloatArray(16_000), 0)
        assertEquals(1, pass.finish().size)
    }

    private class FakeEngine(private val final: Boolean = false) : DiarizingLiveEngine {
        private var calls = 0
        override fun prepare(onStatus: (String) -> Unit) = Unit
        override fun start() = Unit
        override fun accept(samples: FloatArray): List<DiarizedLiveSegment> {
            calls += 1
            return if (!final && calls == 2) {
                listOf(DiarizedLiveSegment(16_000, 8_000, "hello", 1L))
            } else {
                emptyList()
            }
        }
        override fun finish(): List<DiarizedLiveSegment> =
            if (final) listOf(DiarizedLiveSegment(0, 8_000, "bye", 2L)) else emptyList()
        override fun partialText(): String = if (calls == 1) "hel" else ""
        override fun close() = Unit
    }
}
