package com.kiku.ml.acoustic

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticAnalyzerTest {
    // Markers distinguish offsets during framing; the optional real graph check uses public PCM.
    private fun marked(size: Int) = FloatArray(size) { (it + 1) / 200_000f }
    private fun events(index: Int, score: Float) = FloatArray(521).also { it[index] = score }
    private fun logits(index: Int) = FloatArray(9).also { it[index] = 8f }

    @Test
    fun `no consent too short or invalid audio opens neither graph`() {
        val analyzer = AcousticAnalyzer({ throw AssertionError() }, { throw AssertionError() })
        analyzer.use {
            assertEquals(AcousticResult(), it.analyze(marked(40_000), aed = false, ser = false))
            assertEquals(AcousticResult(), it.analyze(marked(15_599), aed = true, ser = true))
            val bad = marked(20_000).also { clip -> clip[12] = Float.NaN }
            assertEquals(AcousticResult(), it.analyze(bad, aed = true, ser = true))
        }
        assertThrows(IllegalStateException::class.java) { analyzer.analyze(marked(20_000), true, true) }
    }

    @Test
    fun `only allowed events reach caller with merged clip times strongest score and real tail`() {
        val input = marked(24_000)
        val offsets = mutableListOf<Float>()
        val detector = AcousticModel { clip ->
            assertEquals(15_600, clip.size)
            offsets += clip.first()
            events(12, if (offsets.size == 2) .8f else .5f).apply {
                this[0] = .9f
                this[1] = .9f
                this[23] = .499f
                if (offsets.size == 3) this[42] = .7f
            }
        }
        AcousticAnalyzer({ detector }, { throw AssertionError() }).use {
            val result = it.analyze(input, aed = true, ser = false)
            assertEquals(listOf(input[0], input[7680], input[8400]), offsets)
            assertEquals(listOf(
                AcousticEvent("whispering", 0L, 1500L, .8f),
                AcousticEvent("coughing", 525L, 1500L, .7f)
            ), result.events)
            assertNull(result.expression)
        }
    }

    @Test
    fun `expression competes against all nine outputs clips overshoot and never edits raw audio`() {
        val input = marked(112_000).also { it[8001] = 1.5f }
        val scores = listOf(logits(3), logits(5), logits(8), FloatArray(9) { .1f })
        var i = 0
        val evaluator = AcousticModel { audio ->
            assertEquals(96_000, audio.size)
            assertEquals(input[8000], audio[0], 0f)
            assertEquals(1f, audio[1], 0f)
            scores[i++]
        }
        AcousticAnalyzer({ throw AssertionError() }, { evaluator }).use {
            val found = it.analyze(input, aed = false, ser = true)
            assertTrue(found.events.isEmpty())
            assertEquals("happy", found.expression?.label)
            assertTrue(requireNotNull(found.expression).score in .99f..1f)
            repeat(3) { _ -> assertNull(it.analyze(input, false, true).expression) }
        }
        assertEquals(1.5f, input[8001], 0f)
    }

    @Test
    fun `failure disables only the broken engine and close releases each graph once`() {
        var closed = 0
        var attempts = 0
        val broken = object : AcousticModel {
            override fun predict(pcm: FloatArray): FloatArray {
                attempts++
                return events(12, Float.NaN)
            }
            override fun close() { closed++ }
        }
        val good = object : AcousticModel {
            override fun predict(pcm: FloatArray) = logits(4)
            override fun close() { closed++ }
        }
        val warnings = mutableListOf<String>()
        val analyzer = AcousticAnalyzer({ broken }, { good }, warnings::add)
        analyzer.use {
            repeat(2) {
                val result = analyzer.analyze(marked(18_000), true, true)
                assertTrue(result.events.isEmpty())
                assertEquals("neutral", result.expression?.label)
            }
            assertEquals(1, closed)
        }
        analyzer.close()
        assertEquals(2, closed)
        assertEquals(1, attempts)
        assertEquals(1, warnings.size)
    }

    @Test
    fun `unavailable native library leaves valid events and never includes paths in warnings`() {
        val warnings = mutableListOf<String>()
        AcousticAnalyzer({ AcousticModel { events(13, .6f) } }, {
            throw UnsatisfiedLinkError("sensitive/path")
        }, warnings::add).use {
            val result = it.analyze(marked(16_000), true, true)
            assertEquals("laughter", result.events.single().kind)
            assertNull(result.expression)
        }
        assertTrue("sensitive" !in warnings.single())
    }

    @Test
    fun `broken release cannot suppress the independent expression result`() {
        val broken = object : AcousticModel {
            override fun predict(pcm: FloatArray): FloatArray = error("native prediction failed")
            override fun close() = error("native release failed")
        }
        AcousticAnalyzer({ broken }, { AcousticModel { logits(4) } }).use {
            val result = it.analyze(marked(18_000), true, true)
            assertTrue(result.events.isEmpty())
            assertEquals("neutral", result.expression?.label)
        }
    }

    @Test
    fun `caller cancellation between windows prevents further model work`() {
        var calls = 0
        val detector = AcousticModel { calls++; events(12, .6f) }
        AcousticAnalyzer({ detector }, { throw AssertionError() }, { throw AssertionError() }).use { analyzer ->
            assertThrows(CancellationException::class.java) {
                analyzer.analyze(marked(48_000), true, true) { if (calls == 1) throw CancellationException() }
            }
            assertEquals(1, calls)
            assertEquals("whispering", analyzer.analyze(marked(15_600), true, false).events.single().kind)
        }
    }
}
