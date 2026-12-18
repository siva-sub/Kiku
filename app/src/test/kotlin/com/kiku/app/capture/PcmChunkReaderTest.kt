package com.kiku.app.capture

import com.kiku.pipeline.audio.PcmTape
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The muxer must not hold a two-hour meeting in memory, and left must stay the microphone. Both properties
 * are decided here, before MediaCodec sees a byte.
 */
class PcmChunkReaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun shorts(vararg values: Int) = ShortArray(values.size) { values[it].toShort() }

    private fun tape(name: String, values: ShortArray): PcmTape =
        PcmTape(File(tmp.root, name)).also { it.append(values) }

    @Test
    fun `two tapes are interleaved with the microphone first in every frame`() {
        val me = tape("me.pcm", shorts(1, 2, 3))
        val them = tape("them.pcm", shorts(11, 12, 13))
        val reader = PcmChunkReader(me, them, chunkFrames = 2)

        assertEquals(2, reader.channels)
        assertEquals(3L, reader.totalFrames)
        assertArrayEquals(shorts(1, 11, 2, 12), reader.readChunk())
        assertArrayEquals(shorts(3, 13), reader.readChunk())
        assertNull(reader.readChunk())
    }

    @Test
    fun `a stream that ended early is padded with silence, never shifted`() {
        val me = tape("me.pcm", shorts(1, 2, 3, 4))
        val them = tape("them.pcm", shorts(11))
        val reader = PcmChunkReader(me, them, chunkFrames = 4)

        assertArrayEquals(shorts(1, 11, 2, 0, 3, 0, 4, 0), reader.readChunk())
        assertNull(reader.readChunk())
    }

    @Test
    fun `a mono session produces one channel and no invented right side`() {
        val me = tape("me.pcm", shorts(5, 6))
        val reader = PcmChunkReader(me, null, chunkFrames = 4)

        assertEquals(1, reader.channels)
        assertArrayEquals(shorts(5, 6), reader.readChunk())
    }

    @Test
    fun `the muxer never reads past the longest stream`() {
        val reader = PcmChunkReader(tape("me.pcm", shorts()), null, chunkFrames = 2)
        assertEquals(0L, reader.totalFrames)
        assertNull(reader.readChunk())
    }
}
