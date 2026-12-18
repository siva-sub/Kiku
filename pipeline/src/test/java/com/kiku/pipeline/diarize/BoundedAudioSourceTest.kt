package com.kiku.pipeline.diarize

import com.kiku.pipeline.asr.FloatArrayAudioSource
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A long recording must never be read as one array. The bounded view is the sentinel that makes that a
 * contract rather than a convention: asking for more than the ceiling fails before touching the tape.
 */
class BoundedAudioSourceTest {

    @Test
    fun `a read above the ceiling is refused`() {
        val source = BoundedAudioSource(FloatArrayAudioSource(FloatArray(32)), maxReadSamples = 16)
        assertThrows(IllegalArgumentException::class.java) { source.read(0, 17) }
    }

    @Test
    fun `the last read returns only the samples that exist`() {
        val samples = FloatArray(10) { it.toFloat() }
        val source = BoundedAudioSource(FloatArrayAudioSource(samples), maxReadSamples = 4)
        assertArrayEquals(floatArrayOf(8f, 9f), source.read(8, 4), 0f)
    }

    @Test
    fun `chunked reads stop when the caller is cancelled`() = runTest {
        val source = BoundedAudioSource(FloatArrayAudioSource(FloatArray(80_000)), maxReadSamples = 16_000)
        var chunks = 0
        val job = launch {
            source.readChunks(16_000) { _, _ ->
                chunks += 1
                currentCoroutineContext().cancel()
            }
        }
        job.join()
        assertEquals(1, chunks)
        assertTrue(job.isCancelled)
    }
}
