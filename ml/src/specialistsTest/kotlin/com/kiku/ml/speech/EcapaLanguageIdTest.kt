package com.kiku.ml.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp

class EcapaLanguageIdTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `a truncated or duplicate language index fails before opening the graph`() {
        val labels = temporary.newFile()
        val model = temporary.newFile()
        for (count in listOf(1, 107)) {
            labels.writeText("en: English\n".repeat(count))
            assertThrows(IllegalArgumentException::class.java) { EcapaLanguageId(model, labels) }
        }
    }

    /** Local-only integration test using the pinned Cabin LID graph and VoxNexus mono test WAVs. */
    @Test
    fun `one session identifies both languages on buffered and complete recordings then closes`() {
        val directory = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to the local evaluation directory", !directory.isNullOrBlank())
        val root = File(requireNotNull(directory))
        val lid = EcapaLanguageId(root.resolve("lid/ecapa.int8pc.onnx"), root.resolve("lid/labels.txt"))
        lid.use {
            for (expected in listOf("en", "zh")) {
                val samples = readPcm(root.resolve("$expected/test_wavs/0.wav"))
                for (window in listOf(samples.copyOf(24_000), samples)) {
                    val start = System.nanoTime()
                    val logp = lid.scores(window)
                    val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
                    val top = logp.maxBy { it.value }
                    println("LID ${window.size / 16} ms: ${top.key} logp=${top.value}, elapsed=${elapsedMs} ms")
                    assertEquals(expected, top.key)
                    assertEquals(107, logp.size)
                    assertTrue(logp.values.all { it.isFinite() && it <= 0.0 })
                    assertEquals(1.0, logp.values.sumOf { exp(it) }, 1e-5)
                }
                assertThrows(IllegalArgumentException::class.java) { lid.scores(samples.copyOf(639)) }
                samples[0] = Float.NaN
                assertThrows(IllegalArgumentException::class.java) { lid.scores(samples) }
            }
        }
        lid.close()
        val samples = readPcm(root.resolve("en/test_wavs/0.wav"))
        assertThrows(IllegalStateException::class.java) { lid.scores(samples) }
    }

    private fun readPcm(file: File): FloatArray {
        val pcm = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        require(pcm.getShort(20).toInt() == 1 && pcm.getShort(22).toInt() == 1)
        require(pcm.getInt(24) == 16_000 && pcm.getShort(34).toInt() == 16)
        // The Mandarin sample includes a LIST chunk before data.
        pcm.position(12)
        while (pcm.remaining() >= 8) {
            val id = pcm.int
            val size = pcm.int
            if (id == 0x61746164) return FloatArray(size / 2) { pcm.short / 32_768f }
            pcm.position(pcm.position() + size + (size and 1))
        }
        error("Missing WAV data chunk")
    }
}
