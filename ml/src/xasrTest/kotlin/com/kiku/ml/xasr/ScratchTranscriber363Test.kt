package com.kiku.ml.xasr

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real scratch graph; only the authenticated, non-speech frontend test vectors. */
class ScratchTranscriber363Test {
    @Test
    fun rejectsMissingGraph() {
        assertThrows(IllegalArgumentException::class.java) {
            ScratchTranscriber363.open(File(""), byteArrayOf(), null)
        }
    }

    @Test
    fun oneFinishPerStreamAcrossArbitraryPcmSplits() {
        val folder = System.getenv("KIKU_GQA299")
        val table = System.getenv("KIKU_PIECES363")
        val counts = System.getenv("KIKU_PRIOR363")
        assumeTrue(!folder.isNullOrBlank() && !table.isNullOrBlank() && !counts.isNullOrBlank())
        val graph = File(folder, "gqa.onnx")
        val model = ScratchTranscriber363.open(graph, File(table).readBytes(), File(counts).readBytes())
        model.use { m ->
            check(runCatching { m.push(floatArrayOf()) }.isFailure)
            m.start()
            check(runCatching { m.start() }.isFailure)
            check(m.finish() == Preview363(1, "", "", true))
            m.start()
            check(runCatching { m.push(floatArrayOf(Float.NaN)) }.isFailure)
            check(m.push(FloatArray(5239)).isEmpty())
            check(!m.push(FloatArray(1)).single().final)
            m.discard()
            check(runCatching { m.finish() }.isFailure)
            val fixtures = mapOf(
                "signals.bin" to "5c1a4c3a0a404f65867b5116b5d4e00b5718aca236416ea8f8ebe0b53e4031cc",
                "tones.bin" to "640ccf2f92bb4554b1d3287a62b7656ddd969921b829c1b6af5a262e1dd54335",
            )
            var cases = 0
            var previews = 0
            var nonempty = 0
            for ((name, pin) in fixtures) {
                val data = ByteBuffer.wrap(File(folder, name).readBytes().verified363(pin)).order(ByteOrder.LITTLE_ENDIAN)
                check(data.int == 299)
                repeat(data.int) {
                    val samples = data.int
                    val frames = data.int
                    val stacks = data.int
                    val pcm = FloatArray(samples) { data.float }
                    data.position(data.position() + (frames * 80 + stacks) * 4)
                    val first = trace(m, pcm, intArrayOf(samples))
                    val split = trace(m, pcm, intArrayOf(1, 79, 140, 159, 320, 19, 4096, 5239))
                    check(first == split)
                    cases++
                    previews += first.size - 1
                    nonempty += first.count { it.draft.isNotEmpty() }
                }
                check(!data.hasRemaining())
            }
            check(cases == 18 && nonempty > 0)
            println("signals=$cases live=$previews drafts=$nonempty")
        }
        check(runCatching { model.start() }.isFailure)
    }

    private fun trace(m: ScratchTranscriber363, pcm: FloatArray, sizes: IntArray): List<Preview363> {
        m.start()
        val results = mutableListOf<Preview363>()
        var pos = 0
        var i = 0
        while (pos < pcm.size) {
            val end = minOf(pos + sizes[i++ % sizes.size], pcm.size)
            results.addAll(m.push(pcm.copyOfRange(pos, end)))
            check(results.size == maxOf(0, (end - 120) / 5120))
            check(m.push(floatArrayOf()).isEmpty())
            pos = end
        }
        results.add(m.finish())
        check(runCatching { m.finish() }.isFailure)
        check(runCatching { m.push(floatArrayOf(0f)) }.isFailure)
        for ((index, event) in results.withIndex()) {
            check(event.revision == index + 1 && event.final == (index == results.lastIndex))
            if (index > 0) check(event.stable.startsWith(results[index - 1].stable))
        }
        return results
    }
}
