package com.kiku.ml.xasr

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Early397Test {
    private val root = File(requireNotNull(System.getenv("KIKU_EARLY397"))).parentFile
    private val table = root.resolve("revision363/pieces-private.bin").readBytes()
    private val prior = root.resolve("prior284/prior.bin").readBytes()
    private val graph = root.resolve("mobile374/joint.onnx")

    @Test fun exactPhysicalCutAndChunkInvarianceOnRealSpeech() {
        val input = root.resolve("return396/train-000-private.bin").inputStream().use { it.readNBytes(50000) }
        val wav = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val x = FloatArray(wav.remaining()) { wav.get() / 32768f }
        require(x.size == 25000 && x.any { it != 0f })
        val expected = Revision374.open(graph, table, prior).use { it.start().use { a -> a.push(x) + a.finish() } }
        Early397.open(graph, table, prior).use { model ->
            val one = model.start(Mode397.ALL).use { it.push(x) + it.finish() }
            assertEquals(expected, one.filterNot { it.early }.mapIndexed { i, v -> v.value.copy(revision = i + 1) })
            val a = model.start(Mode397.ALL)
            val b = model.start(Mode397.ALL)
            assertThrows(IllegalStateException::class.java) { model.start(Mode397.ALL) }
            val split = mutableListOf<Tick397>()
            var at = 0
            for (end in listOf(1, 5239, 5240, 7799, 7800, 10359, 10360, 12800, 15000, 25000)) {
                split += a.push(x.copyOfRange(at, end))
                assertTrue(b.push(FloatArray(end - at)).all { it.value.text.isEmpty() })
                assertEquals(maxOf(0, (end - 120) / 5120), split.count { !it.early })
                assertEquals(maxOf(0, (end - 2680) / 5120), a.opportunities)
                assertEquals(one.filter { !it.value.final && it.samples <= end }, split)
                at = end
            }
            split += a.finish()
            assertEquals(one, split)
            assertEquals(0, b.calls)
            assertEquals("", b.finish().value.text)
            assertThrows(IllegalStateException::class.java) { a.finish() }
            model.start().use { baseline ->
                assertThrows(IllegalArgumentException::class.java) { baseline.push(floatArrayOf(Float.NaN)) }
                assertThrows(IllegalArgumentException::class.java) { baseline.push(FloatArray(2621440)) }
                assertEquals(expected, (baseline.push(x) + baseline.finish()).map { it.value })
                assertEquals(0, baseline.calls)
            }
            for (end in listOf(0, 1, 5240, 7799, 7800, 7801, 10359, 10360)) {
                model.start(Mode397.ALL).use { line ->
                    val live = line.push(x.copyOf(end))
                    assertEquals(one.filter { !it.value.final && it.samples <= end }, live)
                    val before = line.calls
                    assertTrue(line.finish().value.final)
                    assertEquals(before, line.calls)
                }
            }
            val cancelled = model.start(Mode397.ALL)
            model.close()
            assertThrows(IllegalStateException::class.java) { cancelled.finish() }
        }
    }
}
