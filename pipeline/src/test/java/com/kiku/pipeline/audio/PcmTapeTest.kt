package com.kiku.pipeline.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PcmTapeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun shorts(vararg values: Int) = ShortArray(values.size) { values[it].toShort() }

    @Test
    fun `appended samples come back unchanged in order`() {
        val tape = PcmTape(File(tmp.root, "a.pcm"))
        tape.append(shorts(1, -2, 3))
        tape.append(shorts(4))
        assertArrayEquals(shorts(1, -2, 3, 4), tape.read())
    }

    @Test
    fun `a range read starts where it is asked to`() {
        val tape = PcmTape(File(tmp.root, "b.pcm")).also { it.append(shorts(10, 11, 12, 13, 14)) }
        assertArrayEquals(shorts(12, 13), tape.read(fromSample = 2, count = 2))
    }

    @Test
    fun `reading past the end returns what exists, not silent padding`() {
        val tape = PcmTape(File(tmp.root, "c.pcm")).also { it.append(shorts(1, 2, 3)) }
        assertArrayEquals(shorts(3), tape.read(fromSample = 2, count = 99))
        assertEquals(0, tape.read(fromSample = 99, count = 5).size)
    }

    @Test
    fun `duration follows the sample count at sixteen kilohertz`() {
        val tape = PcmTape(File(tmp.root, "d.pcm")).also { it.append(ShortArray(16_000)) }
        assertEquals(16_000L, tape.sampleCount())
        assertEquals(1_000L, tape.durationMs())
        assertEquals(0L, PcmTape(File(tmp.root, "missing.pcm")).durationMs())
    }

    @Test
    fun `a short write of fewer samples than the array holds is honoured`() {
        val tape = PcmTape(File(tmp.root, "e.pcm")).also { it.append(shorts(1, 2, 3, 4), count = 2) }
        assertEquals(2L, tape.sampleCount())
    }

    @Test
    fun `delete removes the tape`() {
        val file = File(tmp.root, "f.pcm")
        val tape = PcmTape(file).also { it.append(shorts(1)) }
        assertTrue(file.exists())
        assertTrue(tape.delete())
        assertFalse(file.exists())
        assertEquals(0L, tape.sampleCount())
    }

    private fun assertArrayEquals(expected: ShortArray, actual: ShortArray) {
        assertEquals("sizes differ", expected.size, actual.size)
        expected.indices.forEach { i ->
            assertEquals("index $i", expected[i].toInt(), actual[i].toInt())
        }
    }
}
