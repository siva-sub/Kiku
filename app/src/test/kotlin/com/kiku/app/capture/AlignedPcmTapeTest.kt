package com.kiku.app.capture

import com.kiku.pipeline.audio.PcmTape
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Two capture streams are written by two threads against one session clock. A tape that is late must be
 * padded, not shifted, or the stereo mux puts the reader's voice on the other person's ears.
 */
class AlignedPcmTapeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun shorts(vararg values: Int) = ShortArray(values.size) { values[it].toShort() }

    private fun tape(name: String) = AlignedPcmTape(File(tmp.root, name)).also { it.open() }

    @Test
    fun `sequential appends land exactly where the timebase says`() {
        tape("a.pcm").use { t ->
            t.append(startSample = 0, shorts(1, 2, 3))
            t.append(startSample = 3, shorts(4, 5))
            assertEquals(5L, t.sampleCount())
        }
        assertArrayEquals(shorts(1, 2, 3, 4, 5), PcmTape(File(tmp.root, "a.pcm")).read())
    }

    @Test
    fun `a stream that starts late is padded with leading silence`() {
        tape("b.pcm").use { t ->
            t.append(startSample = 4, shorts(7, 8))
            assertEquals(6L, t.sampleCount())
        }
        assertArrayEquals(shorts(0, 0, 0, 0, 7, 8), PcmTape(File(tmp.root, "b.pcm")).read())
    }

    @Test
    fun `an append that overlaps already written audio keeps the written prefix`() {
        tape("c.pcm").use { t ->
            t.append(startSample = 0, shorts(1, 2, 3, 4))
            // The reader thread woke late after a resume; two samples already exist at positions 2 and 3.
            t.append(startSample = 2, shorts(9, 9, 5, 6))
            assertEquals(6L, t.sampleCount())
        }
        assertArrayEquals(shorts(1, 2, 3, 4, 5, 6), PcmTape(File(tmp.root, "c.pcm")).read())
    }

    @Test
    fun `an append wholly behind the write head writes nothing`() {
        tape("d.pcm").use { t ->
            t.append(startSample = 0, shorts(1, 2, 3, 4))
            val written = t.append(startSample = 1, shorts(9, 9))
            assertEquals(0L, written)
            assertEquals(4L, t.sampleCount())
        }
    }

    @Test
    fun `a gap larger than one chunk is padded in bounded blocks`() {
        tape("e.pcm").use { t ->
            t.append(startSample = 70_000, shorts(1))
            assertEquals(70_001L, t.sampleCount())
        }
        assertEquals(0, PcmTape(File(tmp.root, "e.pcm")).read(fromSample = 69_999, count = 1)[0].toInt())
        assertEquals(1, PcmTape(File(tmp.root, "e.pcm")).read(fromSample = 70_000, count = 1)[0].toInt())
    }
}
