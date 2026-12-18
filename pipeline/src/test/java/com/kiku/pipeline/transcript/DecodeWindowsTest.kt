package com.kiku.pipeline.transcript

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeWindowsTest {

    private fun span(startMs: Long, endMs: Long) =
        DecodeWindows.Span(startMs * 16, endMs * 16)

    @Test
    fun `merges spans separated by a short pause`() {
        val windows = DecodeWindows.group(listOf(span(0, 2_000), span(2_300, 4_000)))
        assertEquals(1, windows.size)
        assertEquals(0, windows[0].startSample)
        assertEquals(4_000 * 16L, windows[0].endSample)
    }

    @Test
    fun `a long silence starts a new window`() {
        val windows = DecodeWindows.group(listOf(span(0, 2_000), span(5_000, 6_000)))
        assertEquals(2, windows.size)
        assertEquals(5_000, windows[1].startMs)
    }

    @Test
    fun `a window never exceeds the configured length`() {
        val spans = (0 until 10).map { span(it * 5_000L, it * 5_000L + 4_000L) }
        val windows = DecodeWindows.group(spans, DecodeWindows.Rules(maxWindowMs = 30_000, mergeGapMs = 2_000))
        assertTrue(windows.isNotEmpty())
        assertTrue(windows.all { it.sampleCount <= 30_000 * 16 })
    }

    @Test
    fun `unsorted input is handled and empty input yields nothing`() {
        val windows = DecodeWindows.group(listOf(span(5_000, 6_000), span(0, 2_000)))
        assertEquals(2, windows.size)
        assertEquals(0, windows[0].startSample)
        assertTrue(DecodeWindows.group(emptyList()).isEmpty())
    }

    @Test
    fun `a single 45 second span splits at the default 30 second maximum`() {
        assertEquals(
            listOf(DecodeWindow(0, 480_000, 0), DecodeWindow(480_000, 240_000, 30_000)),
            DecodeWindows.group(listOf(span(0, 45_000)))
        )
    }

    @Test
    fun `a split span tail can still merge across a short pause`() {
        val spans = listOf(DecodeWindows.Span(1, 40), DecodeWindows.Span(56, 63))
        val rules = DecodeWindows.Rules(maxWindowMs = 2, mergeGapMs = 1)
        assertEquals(listOf(DecodeWindow(1, 32, 0), DecodeWindow(33, 30, 2)), DecodeWindows.group(spans, rules))
    }

    @Test
    fun `an overlapping suffix that does not fit starts at the preceding window end`() {
        val spans = listOf(span(15_000, 40_000), span(0, 25_000), span(10_000, 20_000), span(0, 25_000))
        assertEquals(
            listOf(DecodeWindow(0, 400_000, 0), DecodeWindow(400_000, 240_000, 25_000)),
            DecodeWindows.group(spans)
        )
    }

    @Test
    fun `a short gap is bridged only when the entire next span fits`() {
        val before = DecodeWindows.Span(15, 30)
        val eligible = DecodeWindows.Span(46, 63)
        val rules = DecodeWindows.Rules(maxWindowMs = 3, mergeGapMs = 1)
        assertEquals(listOf(DecodeWindow(15, 48, 0)), DecodeWindows.group(listOf(before, eligible), rules))
        assertEquals(
            listOf(DecodeWindow(15, 15, 0), DecodeWindow(46, 18, 2)),
            DecodeWindows.group(listOf(before, eligible.copy(endSample = 64)), rules)
        )
        assertEquals(
            listOf(DecodeWindow(15, 15, 0), DecodeWindow(47, 16, 2)),
            DecodeWindows.group(listOf(before, eligible.copy(startSample = 47)), rules)
        )
    }

    @Test
    fun `sample offsets near Long max stay exact without making the merge threshold wrap`() {
        val start = Long.MAX_VALUE - 21
        val spans = listOf(DecodeWindows.Span(start, start + 2), DecodeWindows.Span(start + 15, Long.MAX_VALUE))
        val windows = DecodeWindows.group(spans, DecodeWindows.Rules(maxWindowMs = 2, mergeGapMs = Long.MAX_VALUE))
        assertEquals(listOf(DecodeWindow(start, 21, start / 16)), windows)
        assertEquals(Long.MAX_VALUE, windows.single().endSample)
    }

    @Test
    fun `impossible group lengths fail promptly rather than truncating counts`() {
        assertThrows(IllegalArgumentException::class.java) {
            DecodeWindows.group(listOf(DecodeWindows.Span(0, Long.MAX_VALUE)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DecodeWindows.group(listOf(span(0, 1)), DecodeWindows.Rules(maxWindowMs = Long.MAX_VALUE))
        }
    }

    @Test
    fun `valid samples in irregular spans are covered once in order with bounded nonnegative windows`() {
        val random = Random(29)
        repeat(100) {
            val spans = listOf(DecodeWindows.Span(-12, 7), DecodeWindows.Span(Long.MIN_VALUE, -1)) + List(20) {
                val start = random.nextLong(-16, 192)
                DecodeWindows.Span(start, start + random.nextLong(-16, 48))
            }
            val rules = DecodeWindows.Rules(maxWindowMs = 2, mergeGapMs = 1)
            val windows = DecodeWindows.group(spans.shuffled(random), rules)
            assertTrue(windows.zipWithNext().all { (left, right) -> left.endSample <= right.startSample })
            assertTrue(windows.all {
                it.startSample >= 0 && it.startMs == it.startSample / 16 && it.sampleCount in 1..32
            })
            for (sample in 0L..240L) {
                if (spans.any { sample in it.startSample until it.endSample }) {
                    assertEquals(1, windows.count { sample in it.startSample until it.endSample })
                }
            }
        }
    }

    @Test
    fun `whole capture splits at the default maximum and retains a partial tail`() {
        assertEquals(emptyList<DecodeWindow>(), DecodeWindows.wholeCapture(0))
        assertEquals(listOf(DecodeWindow(0, 1, 0)), DecodeWindows.wholeCapture(1))
        assertEquals(listOf(DecodeWindow(0, 480_000, 0)), DecodeWindows.wholeCapture(480_000))
        assertEquals(
            listOf(
                DecodeWindow(0, 480_000, 0),
                DecodeWindow(480_000, 480_000, 30_000),
                DecodeWindow(960_000, 17, 60_000)
            ),
            DecodeWindows.wholeCapture(960_017)
        )
    }

    @Test
    fun `whole capture has no gap or overlap with a custom maximum`() {
        val rules = DecodeWindows.Rules(maxWindowMs = 1, mergeGapMs = 0)
        for (sampleCount in 1L..257L) {
            val windows = DecodeWindows.wholeCapture(sampleCount, rules)
            assertEquals(0L, windows.first().startSample)
            assertEquals(sampleCount, windows.last().endSample)
            assertTrue(windows.zipWithNext().all { (left, right) -> left.endSample == right.startSample })
            assertTrue(windows.all { it.sampleCount in 1..16 && it.startMs == it.startSample / 16 })
        }
    }

    @Test
    fun `whole capture keeps offsets beyond Int range with the largest supported window`() {
        val maxWindowMs = Int.MAX_VALUE / 16L
        val maxSamples = maxWindowMs * 16
        val sampleCount = 2 * maxSamples + 19
        assertEquals(
            listOf(
                DecodeWindow(0, maxSamples.toInt(), 0),
                DecodeWindow(maxSamples, maxSamples.toInt(), maxWindowMs),
                DecodeWindow(2 * maxSamples, 19, 2 * maxWindowMs)
            ),
            DecodeWindows.wholeCapture(sampleCount, DecodeWindows.Rules(maxWindowMs = maxWindowMs))
        )
    }

    @Test
    fun `whole capture rejects negative counts and unsupported window geometry`() {
        assertThrows(IllegalArgumentException::class.java) { DecodeWindows.wholeCapture(-1) }
        assertThrows(IllegalArgumentException::class.java) { DecodeWindows.wholeCapture(Long.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) {
            DecodeWindows.wholeCapture(1, DecodeWindows.Rules(maxWindowMs = 0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DecodeWindows.wholeCapture(1, DecodeWindows.Rules(maxWindowMs = Long.MAX_VALUE))
        }
    }
}
