package com.kiku.app.audio

import com.kiku.ml.audio.AudioWindow
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

class WindowDenoiserTest {
    @Test
    fun `personal mic removes one delayed hop and never blends the original back in`() {
        for (size in listOf(1, 255, 256, 257, 512, 1067, 9317)) {
            val source = fixture(size)
            var previous = FloatArray(256) { 0.9f }
            var calls = 0
            val model = AudioWindow { input ->
                assertEquals(256, input.size)
                calls++
                previous.also { previous = FloatArray(256) { -input[it] } }
            }
            val filter = personalDenoiser { model }
            assertArrayEquals(ShortArray(size) { (-source[it]).toShort() }, run(filter, source, 371))
            assertEquals((size + 255) / 256 + 1, calls)
            assertFalse(filter.degraded)
        }
    }

    @Test
    fun `enhanced uses the exact central crop and both contexts even at EOF`() {
        for (size in listOf(1, 24_320, 24_321, 28_159, 28_160, 48_640, 83_143)) {
            val source = fixture(size)
            for (packet in listOf(777, 100_000)) {
                var position = 0
                val filter = enhancedDenoiser {
                    AudioWindow { frame ->
                        val expected = FloatArray(32_000) { i ->
                            source.getOrElse(position - 3840 + i) { 0 } / 32768f
                        }
                        assertArrayEquals(expected, frame, 0f)
                        position += 24_320
                        FloatArray(frame.size) { i -> if (i in 3840 until 28_160) -frame[i] else 1f }
                    }
                }
                assertArrayEquals(ShortArray(size) { (-source[it]).toShort() }, run(filter, source, packet))
                assertEquals((size + 24_319) / 24_320, position / 24_320)
            }
        }
    }

    @Test
    fun `only personal mode may degrade on unavailable or broken inference`() {
        val input = fixture(1321)
        val dsp = run(GentleDenoiser(), input, 320)
        for (open in listOf<() -> AudioWindow>(
            { throw UnsatisfiedLinkError() },
            { error("asset missing") },
            { AudioWindow { FloatArray(23) { 0.1f } } },
            { AudioWindow { it.copyOf().apply { this[0] = Float.NaN } } },
            { AudioWindow { throw UnsatisfiedLinkError() } }
        )) {
            val personal = personalDenoiser(open)
            assertArrayEquals(dsp, run(personal, input, 320))
            assertTrue(personal.degraded)
            assertThrows(IllegalStateException::class.java) { run(enhancedDenoiser(open), input, 320) }
        }
    }

    @Test
    fun `cancellation during initialization or inference never enters fallback and closes the model once`() {
        for (create in listOf(::personalDenoiser, ::enhancedDenoiser)) {
            assertThrows(CancellationException::class.java) { create { throw CancellationException() } }
            var closed = 0
            val model = object : AudioWindow {
                override fun run(input: FloatArray): FloatArray = throw CancellationException()
                override fun close() { closed++ }
            }
            val filter = create { model }
            assertThrows(CancellationException::class.java) { run(filter, fixture(286), 200) }
            assertEquals(1, closed)
            assertFalse(filter.degraded)
        }
    }

    @Test
    fun `cancellation between final offline windows never starts the next inference`() {
        var calls = 0
        enhancedDenoiser { AudioWindow { calls++; it } }.use { filter ->
            assertEquals(0, filter.process(fixture(28_159)).size)
            assertThrows(CancellationException::class.java) {
                filter.finish { if (calls > 0) throw CancellationException() }
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun `enhanced PCM saturates without wrapping or applying another normalization`() {
        val input = shortArrayOf(30_000, -28_000, 7, -5)
        val filter = enhancedDenoiser { AudioWindow { x -> FloatArray(x.size) { x[it] * 2 } } }
        assertArrayEquals(shortArrayOf(32767, -32768, 14, -10), run(filter, input, 1))
    }

    private fun fixture(size: Int) = ShortArray(size) { (it * 101 % 59_931 - 29_400).toShort() }

    private fun run(filter: MicDenoiser, source: ShortArray, packet: Int): ShortArray = filter.use {
        val output = ShortArray(source.size)
        var count = 0
        for (i in source.indices step packet) {
            val block = filter.process(source.copyOfRange(i, minOf(i + packet, source.size)))
            block.copyInto(output, count)
            count += block.size
        }
        val tail = filter.finish()
        assertEquals(source.size, count + tail.size)
        tail.copyInto(output, count)
    }
}
