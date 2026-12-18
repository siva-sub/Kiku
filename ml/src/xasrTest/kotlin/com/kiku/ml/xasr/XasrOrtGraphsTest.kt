package com.kiku.ml.xasr

import ai.onnxruntime.OrtEnvironment
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Real-graph smoke on Linux JVM. External fixtures are required when the run is requested. */
class XasrOrtGraphsTest {
    private data class Fixture(val corpus: String, val rows: Array<FloatArray>, val oracle: List<XasrEvent>)

    private fun readFixtures(root: File, expected: String): List<Fixture> {
        val bytes = root.resolve("fixtures.json").readBytes()
        assertEquals(expected, digest(bytes))
        val manifest = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        assertEquals("kiku-xasr-jvm-smoke74-v1", manifest["protocol"].asString)
        assertEquals("d7968705fedfc6e8deaf130f9ff9b8defae77eb53bfe60c5a52a92a55acd9340", manifest["bundle_sha256"].asString)
        assertEquals("mixed-int8", manifest["precision"].asString)
        assertEquals("CPUExecutionProvider", manifest["provider"].asString)
        assertEquals("1.31.1", manifest["ort_python"].asString)
        assertEquals(2, manifest["intra_threads"].asInt)
        val fixtures = manifest.getAsJsonArray("fixtures").mapIndexed { index, element ->
            val q = element.asJsonObject
            val name = "clip-$index.f32"
            assertEquals(name, q["feature_file"].asString)
            val raw = root.resolve(name).readBytes()
            assertEquals(q["feature_sha256"].asString, digest(raw))
            val n = q["feature_frames"].asInt
            assertTrue(n in 45..2500)
            assertEquals(n * 80 * 4, raw.size)
            val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val rows = Array(n) { FloatArray(80).also { buf.get(it) } }
            val oracle = q.getAsJsonArray("events").map {
                val item = it.asJsonObject
                XasrEvent(item["id"].asInt, item["frame"].asInt)
            }
            assertTrue(oracle.isNotEmpty())
            Fixture(q["corpus"].asString, rows, oracle)
        }
        assertEquals(listOf("cv21_en", "fleurs_ms"), fixtures.map { it.corpus })
        return fixtures
    }

    private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).toHexString()

    @Test
    fun exactEventsForRealFeatureReplayWithInterleavedReset() {
        val bundleDir = System.getenv("KIKU_XASR_BUNDLE")
        val fixtureDir = System.getenv("KIKU_XASR_FIXTURES")
        val pin = System.getenv("KIKU_XASR_FIXTURES_SHA256")
        assumeTrue("Set the graph bundle and fixture environment to request this diagnostic",
            fixtureDir != null || pin != null)
        val cases = readFixtures(File(checkNotNull(fixtureDir)), checkNotNull(pin))
        assertEquals("1.31.1", OrtEnvironment.getEnvironment().version)
        val bundle = XasrBundle.load(File(checkNotNull(bundleDir)), XasrPrecision.MixedInt8)
        val backend = XasrOrtGraphs.open(bundle, threads = 2)
        backend.use { graphs ->
            val streams = cases.map { XasrDecodeStream(graphs) }
            val offsets = IntArray(cases.size)
            val shifts = intArrayOf(13, 1, 32, 7, 48, 2)
            var batch = 0
            while (cases.indices.any { offsets[it] < cases[it].rows.size }) {
                for ((i, case) in cases.withIndex()) {
                    val start = offsets[i]
                    val end = minOf(case.rows.size, start + shifts[(batch + i) % shifts.size])
                    if (start < end) streams[i].acceptFeatures(case.rows.copyOfRange(start, end))
                    offsets[i] = end
                }
                batch++
            }
            for ((i, case) in cases.withIndex()) {
                assertTrue("${case.corpus}: expect a real partial", streams[i].events.isNotEmpty())
                streams[i].finish()
                assertEquals("${case.corpus}: exact timed IDs", case.oracle, streams[i].events)
                assertTrue(streams[i].finish().isEmpty())
            }
            val (a, b) = streams
            a.reset()
            assertTrue(a.events.isEmpty())
            a.acceptFeatures(cases.first().rows)
            a.finish()
            assertEquals(cases.first().oracle, a.events)
            assertEquals(cases.last().oracle, b.events)
        }
        backend.close()
        assertThrows(IllegalStateException::class.java) { backend.predict(longArrayOf(-1, 0)) }
        println("Real ORT 1.31.1 mixed-INT8 replay: ${cases.joinToString { "${it.corpus}=${it.oracle.size}" }} exact timed emissions")
    }
}
