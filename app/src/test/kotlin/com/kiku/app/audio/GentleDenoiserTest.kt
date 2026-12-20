package com.kiku.app.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class GentleDenoiserTest {
    @Test
    fun `stationary noise is reduced but quiet harmonics and changing speech stay audible`() {
        val random = Random(13)
        val speech = ShortArray(64073) { i ->
            if (i < 32000) 0 else {
                val t = (i - 32000) / 16000.0
                val phase = 2 * PI * (170 * t + 35 * t * t)
                (1000 * (sin(phase) + 0.75 * sin(2 * phase) + 0.3 * sin(3 * phase))).toInt().toShort()
            }
        }
        val input = ShortArray(speech.size) { (speech[it] + random.nextInt(-600, 601)).toShort() }
        val before = input.copyOf()
        val clean = filter(input, 320)
        assertArrayEquals(before, input)
        assertEquals(input.size, clean.size)
        val steady = 16000 until 31000
        val ratio = sqrt(steady.sumOf { clean[it].toDouble() * clean[it] } /
            steady.sumOf { input[it].toDouble() * input[it] })
        assertTrue("noise amplitude $ratio", ratio in 0.43..0.84)
        val voiced = 32500 until input.size
        val retained = voiced.sumOf { clean[it].toDouble() * speech[it] } /
            voiced.sumOf { speech[it].toDouble() * speech[it] }
        assertTrue("retained projection $retained", retained in 0.84..1.06)
    }

    @Test
    fun `mid-stream model failure retries unreturned frames without speech loss or doubling`() {
        val input = ShortArray(5405) { ((it % 90) - 35).toShort() }
        var closed = false
        val model = object : MicDenoiser {
            var started = false
            override fun process(samples: ShortArray): ShortArray {
                check(!started)
                started = true
                return samples.copyOf(100)
            }
            override fun finish() = error("already failed")
            override fun close() { closed = true }
        }
        val filter = GuardedDenoiser(model)
        val head = filter.process(input.copyOfRange(0, 1000))
        val tail = filter.process(input.copyOfRange(1000, input.size)) + filter.finish()
        assertTrue(closed)
        assertArrayEquals(input.copyOf(100), head)
        assertArrayEquals(filter(input.copyOfRange(100, input.size), 311), tail)
        filter.close()
    }

    @Test
    fun `a missing runtime entry point and a persistently slow processor both switch to local DSP`() {
        var clock = 0L
        var calls = 0
        val model = object : MicDenoiser {
            override fun process(samples: ShortArray): ShortArray {
                calls++
                clock += 150_000_000L
                return samples
            }
            override fun finish() = ShortArray(0)
        }
        val input = ShortArray(320) { (it * 3).toShort() }
        val live = GuardedDenoiser(model) { clock }
        val count = (0 until 24).sumOf { live.process(input).size } + live.finish().size
        assertEquals(24 * input.size, count)
        assertTrue(calls in 1..8)
        val unavailable = GuardedDenoiser(object : MicDenoiser {
            override fun process(samples: ShortArray): ShortArray = throw UnsatisfiedLinkError()
            override fun finish() = error("must not retry")
            override fun close() = throw UnsatisfiedLinkError()
        })
        assertEquals(input.size, unavailable.process(input).size + unavailable.finish().size)
    }

    @Test
    fun `a short tail and transients keep their sample index regardless of decoder packet size`() {
        val random = Random(15)
        for (length in listOf(1, 57, 256, 321, 7811, 32131)) {
            val input = ShortArray(length) { random.nextInt(-40, 41).toShort() }
            val peak = length - 1
            input[peak] = 26000
            val clean = filter(input, 311)
            assertEquals(length, clean.size)
            assertEquals(peak, clean.indices.maxBy { clean[it] })
            assertTrue(clean[peak] > 12000)
            assertArrayEquals(clean, filter(input, 1024))
        }
    }

    private fun filter(input: ShortArray, packet: Int): ShortArray {
        val filter = GentleDenoiser()
        val output = ShortArray(input.size)
        var count = 0
        for (offset in input.indices step packet) {
            val block = filter.process(input.copyOfRange(offset, minOf(input.size, offset + packet)))
            block.copyInto(output, count)
            count += block.size
        }
        val tail = filter.finish()
        tail.copyInto(output, count)
        assertEquals(input.size, count + tail.size)
        filter.close()
        return output
    }
}
