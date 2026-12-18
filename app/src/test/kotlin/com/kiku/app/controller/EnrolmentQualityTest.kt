package com.kiku.app.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrolmentQualityTest {

    private val chunk = 4_000 // 250 ms at 16 kHz

    @Test
    fun `two short utterances from one prompt are not enough`() {
        val oneSpan = EnrolmentQuality.spans(List(6) { true }, chunk)
        assertEquals(1, EnrolmentQuality.usable(oneSpan).size)
        assertNotNull(EnrolmentQuality.rejection(oneSpan))

        val twoSpans = EnrolmentQuality.spans(
            List(6) { true } + List(2) { false } + List(6) { true },
            chunk
        )
        assertEquals(2, EnrolmentQuality.usable(twoSpans).size)
        assertNotNull(EnrolmentQuality.rejection(twoSpans))
    }

    @Test
    fun `single continuous recording contributes disjoint windows from all three prompts`() {
        val speech = EnrolmentQuality.spans(List(120) { true }, chunk)
        val windows = EnrolmentQuality.usable(speech)
        assertEquals(9, windows.size)
        assertTrue(windows.all { it.durationMs == 3_000L })
        assertTrue(windows.zipWithNext().all { (a, b) -> a.endSample <= b.startSample })
        assertTrue(windows.all { it.startSample / 160_000 == (it.endSample - 1) / 160_000 })
        assertNull(EnrolmentQuality.rejection(windows))
    }

    @Test
    fun `long first prompt alone fails while speech from two prompts is enough`() {
        val first = EnrolmentQuality.spans(List(40) { true }, chunk)
        assertNotNull(EnrolmentQuality.rejection(EnrolmentQuality.usable(first)))
        val two = EnrolmentQuality.spans(List(12) { true } + List(28) { false } + List(12) { true }, chunk)
        assertNull(EnrolmentQuality.rejection(EnrolmentQuality.usable(two)))
    }

    @Test
    fun `saturated and invalid samples do not contribute to voice evidence`() {
        val levels = floatArrayOf(0.16f, -0.12f, 0.25f, -0.38f, 0.4f, -0.2f, 0.07f, -0.12f)
        assertTrue(EnrolmentQuality.clean(levels))
        assertTrue(!EnrolmentQuality.clean(levels + -1f))
        assertTrue(!EnrolmentQuality.clean(levels + 32767f / 32768f))
        assertTrue(!EnrolmentQuality.clean(levels + Float.NaN))
    }

    @Test
    fun `rejects silence and short bursts`() {
        assertTrue(EnrolmentQuality.spans(List(20) { false }, chunk).isEmpty())
        assertTrue(EnrolmentQuality.usable(EnrolmentQuality.spans(listOf(true), chunk)).isEmpty())
        assertNotNull(EnrolmentQuality.rejection(emptyList()))
    }

    @Test
    fun `caps one span and never reads past the captured samples`() {
        val samples = FloatArray(300_000) { it.toFloat() }
        val long = EnrolmentQuality.Span(0, 300_000)
        assertEquals(EnrolmentQuality.MAX_SPAN_SAMPLES, EnrolmentQuality.slice(samples, long).size)

        val clipped = EnrolmentQuality.spans(List(6) { true }, chunk, sampleCount = 20_000)
        assertEquals(20_000, clipped.single().endSample)
        assertEquals(1_250L, clipped.single().durationMs)
    }
}
