package com.kiku.ml.futo

import com.kiku.pipeline.transcript.WerScore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the real `stream_c16r4.onnx` graph over the public JFK sample with the adapter's own windowing, cache
 * and flush logic. Skipped unless the graph, weights, metadata and sample are present (they are 400 MB and not
 * committed); set `kiku.futo.stream` and `kiku.asr.sample` to point at them.
 */
class FutoStreamingAsrTest {

    private val modelDir = File(System.getProperty("kiku.futo.stream") ?: "/tmp/futo-stream")
    private val sample = File(System.getProperty("kiku.asr.sample") ?: "/tmp/asr-bakeoff/audio/jfk.wav")
    private val reference =
        "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."

    @Test
    fun `streaming windows, caches and flush recover the sentence`() = runTest {
        assumeTrue(
            "streaming model not present at $modelDir",
            File(modelDir, "stream_c16r4.onnx").isFile &&
                File(modelDir, "asr4all.onnx.data").isFile &&
                File(modelDir, "metadata.json").isFile && sample.isFile
        )
        val audio = readWav(sample)
        val asr = FutoStreamingAsr(modelDir)
        try {
            asr.prepare({}, {})
            asr.startStream()
            var partial = ""
            var offset = 0
            while (offset < audio.size) {
                val until = minOf(audio.size, offset + 4_096)
                partial = asr.accept(audio.copyOfRange(offset, until))
                offset = until
            }
            val finalText = asr.finishSegment()
            assertTrue("partial transcript should be non-empty", partial.isNotBlank())
            val wer = WerScore.score(reference, finalText).wer
            assertTrue("expected WER < 0.15, got $wer for '$finalText'", wer < 0.15)
        } finally {
            asr.close()
        }
    }

    /** Minimal 16-bit PCM mono WAV reader; the fixtures are 16 kHz mono. */
    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 12
        var dataOffset = -1
        var dataSize = 0
        while (cursor + 8 <= bytes.size) {
            val id = String(bytes, cursor, 4, Charsets.US_ASCII)
            val size = buffer.getInt(cursor + 4)
            if (id == "data") {
                dataOffset = cursor + 8
                dataSize = size
                break
            }
            cursor += 8 + size + (size and 1)
        }
        require(dataOffset >= 0) { "no data chunk in ${file.name}" }
        val samples = FloatArray(dataSize / 2)
        for (index in samples.indices) {
            samples[index] = buffer.getShort(dataOffset + index * 2) / 32_768f
        }
        return samples
    }
}
