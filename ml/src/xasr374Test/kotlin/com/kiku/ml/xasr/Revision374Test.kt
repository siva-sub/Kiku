package com.kiku.ml.xasr

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Revision374Test {
    private val root = File(requireNotNull(System.getenv("KIKU_MOBILE374")))
    private val pieces = root.resolve("../revision363/pieces-private.bin").readBytes()
    private val prior = root.resolve("../prior284/prior.bin").readBytes()

    private fun scores(repair: String = "", instant: String = ""): FloatArray {
        val result = FloatArray(12 * 12000) { -90f }
        val sequence = repair.padEnd(4, '\u0000') + instant.padEnd(8, '\u0000')
        sequence.forEachIndexed { i, c -> result[12000 * i + (if (c.code == 0) 0 else c.code + 3)] = 0f }
        return result
    }

    @Test fun prunedDraftCanChangeWithoutASecondWordOrAnotherVoiceLeaking() {
        Search374(ScratchPieces363(pieces), prior).use { reader ->
            val a = reader.start()
            val b = reader.start()
            val first = a.push(scores(instant = "the car"))
            assertEquals("the car", first.text)
            assertFalse(first.final)
            assertEquals("go", b.push(scores(instant = "go")).text)
            val next = a.push(scores("cat", " and"))
            assertTrue(next.stable.startsWith(first.stable))
            assertEquals("the cat and", next.text)
            assertEquals("go", b.end(scores(), 8).text)
            val final = a.end(scores(), 2)
            assertEquals(Preview363(3, "the cat and", "", true), final)
            assertThrows(IllegalStateException::class.java) { a.push(scores()) }
            assertThrows(IllegalStateException::class.java) { b.end(scores(), 1) }
        }
    }

    @Test fun silenceAndEofResolveDeferredSuffixExactlyOnce() {
        Search374(ScratchPieces363(pieces), prior).use { reader ->
            val line = reader.start()
            assertEquals("the car", line.push(scores(instant = "the car")).text)
            line.drain(scores("cat", " now"))
            line.drain(scores())
            assertEquals(Preview363(2, "the cat now", "", true), line.end(scores(), 1))
            assertEquals(Preview363(1, "", "", true), reader.start().empty())
            val cancelled = reader.start()
            cancelled.close()
            assertThrows(IllegalStateException::class.java) { cancelled.push(scores()) }
        }
    }

    @Test fun discardAfterFailureAndOwnerCloseInvalidateOnlyTheirOwnLines() {
        val reader = Search374(ScratchPieces363(pieces), prior)
        val other = reader.start()
        val failed = reader.start()
        failed.push(scores())
        assertThrows(IllegalStateException::class.java) { failed.push(scores().also { it[100] = Float.NaN }) }
        assertThrows(IllegalStateException::class.java) { failed.push(scores()) }
        assertEquals("", other.push(scores()).text)
        reader.close()
        reader.close()
        assertThrows(IllegalStateException::class.java) { other.push(scores()) }
        other.close()
        assertThrows(IllegalArgumentException::class.java) { Search374(ScratchPieces363(pieces), ByteArray(10)) }
    }

    @Test fun oneGraphSupportsTwoInterleavedHistoriesAndOneFinalEach() {
        val wave = FloatArray(35555) { (kotlin.math.sin(it * 0.07) * 0.1).toFloat() }
        Revision374.open(root.resolve("joint.onnx"), pieces, prior).use { model ->
            val expected = model.start().use { it.push(wave) + it.finish() }
            val a = model.start()
            val b = model.start()
            assertThrows(IllegalStateException::class.java) { model.start() }
            assertTrue(a.push(wave.copyOf(5239)).isEmpty())
            assertEquals(Preview363(1, "", "", false), b.push(FloatArray(5240)).single())
            assertEquals(expected.first(), a.push(floatArrayOf(wave[5239])).single())
            assertEquals(Preview363(2, "", "", true), b.finish())
            assertEquals(expected.drop(1), a.push(wave.copyOfRange(5240, wave.size)) + a.finish())
            assertThrows(IllegalStateException::class.java) { a.finish() }
            assertEquals(Preview363(1, "", "", true), model.start().finish())
            model.start().use { discarded ->
                discarded.push(wave)
                assertThrows(IllegalArgumentException::class.java) { discarded.push(floatArrayOf(Float.NaN)) }
                assertThrows(IllegalArgumentException::class.java) { discarded.push(FloatArray(2621440)) }
            }
            assertEquals(expected, model.start().use { it.push(wave) + it.finish() })
            val cancelled = model.start()
            model.close()
            assertThrows(IllegalStateException::class.java) { cancelled.push(wave) }
            assertThrows(IllegalStateException::class.java) { model.start() }
        }
    }
}
