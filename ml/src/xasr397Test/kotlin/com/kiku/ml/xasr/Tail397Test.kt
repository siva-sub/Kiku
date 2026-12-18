package com.kiku.ml.xasr

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class Tail397Test {
    private val root = File(requireNotNull(System.getenv("KIKU_EARLY397"))).parentFile
    private val pieces = ScratchPieces363(root.resolve("revision363/pieces-private.bin").readBytes())
    private val prior = root.resolve("prior284/prior.bin").readBytes()

    private fun scores(old: String = "", new: String = ""): FloatArray {
        val result = FloatArray(12 * 12000) { -90f }
        val sequence = old.padEnd(4, '\u0000') + new.padEnd(8, '\u0000')
        sequence.forEachIndexed { i, c -> result[12000 * i + (if (c.code == 0) 0 else c.code + 3)] = 0f }
        return result
    }

    @Test fun correctionMayBeWrongAndMustNotContaminateEitherSearchHistory() {
        Tail397(pieces, prior).use { reader ->
            val a = reader.start()
            val b = reader.start()
            assertThrows(IllegalStateException::class.java) { reader.start() }
            assertEquals("the car", a.full(scores(new = "the car")).text)
            assertEquals("go", b.full(scores(new = "go")).text)
            val changed = checkNotNull(a.half(scores("cat", " leaked")))
            assertEquals("the cat", changed.preview.text)
            assertEquals(2, changed.preview.revision)
            assertEquals("go", b.end(scores(), 8).text)
            val next = a.full(scores("car", " park"))
            assertEquals("the car park", next.text)
            assertEquals(3, next.revision)
            val final = a.end(scores("k"), 1)
            assertEquals(Preview363(4, "the car park", "", true), final)
            Search374(pieces, prior).use { base ->
                val control = base.start()
                control.push(scores(new = "the car"))
                control.push(scores("car", " park"))
                assertEquals(final.text, control.end(scores("k"), 1).text)
                assertArrayEquals(control.finalIds(), a.finalIds())
            }
        }
    }

    @Test fun noExtraHalfOnFirstRepeatedOrDrainingCall() {
        Tail397(pieces, prior).use { reader ->
            assertThrows(IllegalStateException::class.java) { reader.start().half(scores()) }
            val line = reader.start()
            line.full(scores(new = "the car"))
            assertNull(line.half(scores("cars")))
            assertThrows(IllegalStateException::class.java) { line.half(scores()) }
            val flush = reader.start()
            flush.full(scores())
            flush.drain(scores())
            assertThrows(IllegalStateException::class.java) { flush.half(scores()) }
            val nan = reader.start()
            nan.full(scores(new = "the car"))
            assertThrows(IllegalStateException::class.java) { nan.half(scores("cat").also { it[3] = Float.NaN }) }
            assertThrows(IllegalStateException::class.java) { nan.end(scores(), 1) }
            assertEquals(Preview363(1, "", "", true), reader.start().empty())
            reader.close()
            assertThrows(IllegalStateException::class.java) { reader.start() }
        }
    }

    @Test fun neverChangeAnEarlierWordSeparatorOrCompletedHan() {
        for ((a, b) in listOf("abc" to "ab", "abc" to "abcd", "car" to "ca r", "ok car" to "OK cat",
            "ok car" to "ok\tcat", "ok car" to "ok cat ", "ok " to "ok a", "𠀀車" to "牛車", "車" to "go")) {
            assertNull(open397(a, b))
        }
        assertEquals(3, open397("𠀀\u00a0car", "𠀀\u00a0cat"))
        assertEquals(2, open397("𠀀車", "𠀀馬"))
        assertEquals(3, open397("it தா", "it தி"))
        assertEquals(0, open397("car", "cat"))
    }
}
