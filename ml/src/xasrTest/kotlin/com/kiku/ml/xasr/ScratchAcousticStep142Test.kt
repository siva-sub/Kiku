package com.kiku.ml.xasr

import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

class ScratchAcousticStep142Test {
    @Test
    fun strictPrivateCorpusReplay() {
        val root = System.getProperty("kiku.step142.fixture")
        assumeNotNull(root)
        val d = File(checkNotNull(root))
        val seal = JsonParser.parseString(File(d, "seal.json").readText()).asJsonObject
        val graph = File(d, "acoustic.onnx")
        val graphHash = checkNotNull(System.getProperty("kiku.step142.graphSha256"))
        val graphSize = checkNotNull(System.getProperty("kiku.step142.graphBytes")).toLong()
        val sizes = seal.getAsJsonArray("frames").map { it.asInt }
        assertEquals(153, sizes.size)
        assertEquals(185395, sizes.sum())
        val x = File(d, "features.f32le").readBytes()
        val y = File(d, "argmax.i32le").readBytes()
        assertEquals(seal.get("features_sha256").asString, digest(x))
        assertEquals(seal.get("argmax_sha256").asString, digest(y))
        val a = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN)
        val b = ByteBuffer.wrap(y).order(ByteOrder.LITTLE_ENDIAN)
        val hash = MessageDigest.getInstance("SHA-256")
        val random = Random(142)
        var emits = 0
        var tails = mutableSetOf<Int>()
        val started = System.nanoTime()
        ScratchAcousticStep142.open(graph, graphSize, graphHash, seal.get("vocabulary").asInt).use { stream ->
            for (n in sizes) {
                stream.reset()
                tails.add(n % 12)
                val expected = mutableListOf<Int>()
                var prior = 0
                repeat((n + 3) / 4) {
                    val raw = b.int
                    if (raw != 0 && raw != prior) expected.add(raw)
                    prior = raw
                }
                val emitted = mutableListOf<Int>()
                var left = n
                while (left > 0) {
                    assertTrue(stream.push(floatArrayOf()).isEmpty())
                    val k = minOf(random.nextInt(1, 97), left)
                    emitted.addAll(stream.push(FloatArray(k * 80) { a.float }).toList())
                    left -= k
                }
                emitted.addAll(stream.finish().toList())
                assertArrayEquals(expected.toIntArray(), emitted.toIntArray())
                assertTrue(stream.finish().isEmpty())
                val encoded = ByteBuffer.allocate(4 * (emitted.size + 1)).order(ByteOrder.LITTLE_ENDIAN)
                encoded.putInt(emitted.size)
                emitted.forEach(encoded::putInt)
                hash.update(encoded.array())
                emits += emitted.size
            }
            stream.reset()
            assertTrue(stream.finish().isEmpty())
        }
        assertEquals((0..11).toSet(), tails)
        assertEquals(0, a.remaining())
        assertEquals(0, b.remaining())
        println("scratch-step142 clips=${sizes.size} frames=${sizes.sum()} collapsed_ids=$emits paths_sha256=${hex(hash.digest())} elapsed_ns=${System.nanoTime() - started}")
    }

    private fun digest(x: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(x))
    private fun hex(x: ByteArray) = x.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}
