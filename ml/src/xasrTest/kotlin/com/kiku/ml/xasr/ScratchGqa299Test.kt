package com.kiku.ml.xasr

import com.kiku.ml.xasr.ScratchGqa299.Ending
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Differential tests: real packet model, non-speech signals only, no data bundled. */
class ScratchGqa299Test {
    private val fixtures = mapOf(
        "signals.bin" to "5c1a4c3a0a404f65867b5116b5d4e00b5718aca236416ea8f8ebe0b53e4031cc",
        "tones.bin" to "640ccf2f92bb4554b1d3287a62b7656ddd969921b829c1b6af5a262e1dd54335",
    )

    @Test fun rejectAbsentGraph() {
        assertThrows(IllegalArgumentException::class.java) {
            ScratchGqa299.open(File(""), Ending.HISTORICAL)
        }
    }

    @Test fun historical() = verify(Ending.HISTORICAL)
    @Test fun guard() = verify(Ending.GUARD)

    private fun verify(ending: Ending) {
        val dir = System.getenv("KIKU_GQA299")
        assumeTrue(!dir.isNullOrBlank())
        var clips = 0
        var calls = 0L
        var outputs = 0
        var decisions = 0
        var distance = 0f
        var over = 0
        var bins = 0
        var mismatches = 0
        var unequal = 0
        val model = ScratchGqa299.open(File(dir, "gqa.onnx"), ending)
        model.use { m ->
            check(m.finish().isEmpty() && m.packets == 0L)
            m.reset()
            assertThrows(IllegalArgumentException::class.java) { m.push(floatArrayOf(0f, Float.NaN)) }
            check(m.push(FloatArray(5239)).isEmpty() && m.packets == 0L)
            m.push(FloatArray(1))
            check(m.packets == 1L)
            for ((file, pin) in fixtures) {
                val bytes = File(dir, file).readBytes()
                check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == pin)
                val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                check(data.int == 299)
                repeat(data.int) {
                    val samples = data.int
                    val frames = data.int
                    val stacks = data.int
                    val pcm = FloatArray(samples) { data.float }
                    val expected = FloatArray(frames * 80) { data.float }
                    val symbols = IntArray(stacks) { data.int }
                    val n = (samples + 80) / 160
                    val target = if (ending == Ending.HISTORICAL) n + 66 else ((n + 31) / 32 + 1) * 32
                    check(target <= frames && frames == n + 66 && stacks == (frames + 3) / 4)
                    val reference = List((target + 3) / 4) { symbols[it] }
                    val collapsed = reference.filterIndexed { i, id -> id != 0 && (i == 0 || reference[i - 1] != id) }
                    var first: List<Int>? = null
                    val features = FloatArray(target * 80)
                    for (parts in listOf(intArrayOf(samples), intArrayOf(1, 139, 80, 160, 4095, 6001, 333))) {
                        m.reset()
                        val raw = mutableListOf<Int>()
                        val path = mutableListOf<Int>()
                        var index = 0
                        m.onFrame = { row ->
                            for (v in row) {
                                if (first == null) {
                                    features[index] = v
                                    val d = abs(v - expected[index])
                                    distance = maxOf(d, distance)
                                    if (d > 1e-4f) over++
                                    bins++
                                } else check(features[index] == v)
                                index++
                            }
                        }
                        m.onDecision = { id -> raw.add(id) }
                        var pos = 0
                        var i = 0
                        while (pos < samples) {
                            val end = minOf(pos + parts[i++ % parts.size], samples)
                            path.addAll(m.push(pcm.copyOfRange(pos, end)).toList())
                            check(m.push(floatArrayOf()).isEmpty())
                            pos = end
                        }
                        path.addAll(m.finish().toList())
                        check(m.finish().isEmpty())
                        assertThrows(IllegalStateException::class.java) { m.push(floatArrayOf(0f)) }
                        check(index == features.size && raw.size == reference.size && m.stacks == raw.size.toLong())
                        check(m.packets == (target + 31L) / 32)
                        check(path == raw.filterIndexed { j, id -> id != 0 && (j == 0 || raw[j - 1] != id) })
                        if (first == null) {
                            mismatches += raw.indices.count { raw[it] != reference[it] }
                            if (path != collapsed) unequal++
                            clips++
                            calls += m.packets
                            decisions += raw.size
                            outputs += path.size
                            first = raw
                        } else check(first == raw)
                    }
                }
                check(!data.hasRemaining())
            }
        }
        model.close()
        assertThrows(IllegalStateException::class.java) { model.reset() }
        println("$ending signals=$clips packets=$calls bins=$bins max=$distance over=$over " +
            "decisions=$decisions ids=$outputs mismatches=$mismatches changed=$unequal")
        check(clips == 18 && outputs > 100 && mismatches == 0 && unequal == 0)
    }
}
