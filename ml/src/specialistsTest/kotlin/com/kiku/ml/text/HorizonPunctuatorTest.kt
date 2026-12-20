package com.kiku.ml.text

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class HorizonPunctuatorTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `missing files or an incompatible tokenizer fail before native inference`() {
        val missing = temporary.root.resolve("absent")
        val wrong = temporary.newFile().apply { writeText("{}") }
        assertThrows(IllegalArgumentException::class.java) { HorizonPunctuator(missing, wrong) }
        assertThrows(IllegalArgumentException::class.java) { HorizonPunctuator(wrong, missing) }
        assertThrows(IllegalArgumentException::class.java) { HorizonPunctuator(wrong, wrong) }
    }

    @Test
    fun `interrupted worker cancels before loading either file`() {
        val notAModel = temporary.newFile()
        try {
            Thread.currentThread().interrupt()
            assertThrows(CancellationException::class.java) { HorizonPunctuator(notAModel, notAModel) }
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `only final subwords change case and add punctuation`() {
        val turn = HorizonText("jumpa esok pagi")
        assertEquals("Jumpa esok PAGI.", turn.render(
            intArrayOf(0, 3, 5, 8, 10, 15, 0), intArrayOf(15, 11, 1, 5, 0, 5, 9)
        ))
    }

    @Test
    fun `the last prediction at a shared offset wins and Han stops use full width marks`() {
        val turn = HorizonText("你好世界明天见")
        assertEquals("你好，世界。明天见？", turn.render(
            intArrayOf(0, 1, 1, 2, 4, 6, 7, 0), intArrayOf(0, 3, 0, 6, 3, 0, 9, 0)
        ))
    }

    @Test
    fun `inference normalization cannot erase identifiers names amounts or existing stops`() {
        val raw = "  iPhone\tAB-19a  a.B@example.org  10:30 1,200.50! 你好，世界？"
        val turn = HorizonText(raw)
        assertEquals("iphone ab-19a a.b@example.org 10:30 1,200.50 你好世界", turn.input)
        val ends = IntArray(turn.input.length) { it + 1 }
        assertEquals(raw, turn.render(ends, IntArray(ends.size) { 2 }))
        assertEquals(raw, turn.render(ends, IntArray(ends.size)))
    }

    @Test
    fun `prediction never duplicates an existing mark or changes source spacing`() {
        val turn = HorizonText("hello,   world!\n明天见。")
        assertEquals("hello world 明天见", turn.input)
        assertEquals("Hello,   world!\n明天见。", turn.render(
            intArrayOf(5, 11, 15), intArrayOf(7, 3, 9)
        ))
        val spaced = HorizonText("hello !  next - item")
        assertEquals("Hello !  next - item.", spaced.render(
            intArrayOf(5, 10, 12, 17), intArrayOf(4, 12, 3, 3)
        ))
    }

    /** Token ids and offsets from Hugging Face tokenizers for the pinned Horizon JSON. */
    @Test
    fun `real BPE matches multilingual reference sequences including UTF-8 fallback`() {
        val tokenizer = HorizonTokenizer(localFiles().resolve("tokenizer.json"))
        fun verify(text: String, ids: LongArray, ends: IntArray) {
            val encoded = requireNotNull(tokenizer.encode(text))
            assertArrayEquals(ids, encoded.ids)
            assertArrayEquals(ends, encoded.ends)
        }
        verify("hello can you please call me",
            longArrayOf(2, 25612, 798, 692, 3743, 2409, 682, 1), intArrayOf(0, 5, 9, 13, 20, 25, 28, 0))
        verify("我们明天几点开会",
            longArrayOf(2, 118772, 81082, 217088, 235809, 235596, 1), intArrayOf(0, 2, 4, 6, 7, 8, 0))
        verify("boleh kita jumpa esok pagi",
            longArrayOf(2, 46441, 15427, 28818, 569, 875, 1124, 78212, 1), intArrayOf(0, 5, 10, 14, 16, 19, 21, 26, 0))
        verify("நாளை நாம் எப்போது சந்திக்கலாம்",
            longArrayOf(2, 175661, 96797, 30522, 112079, 38582, 26250, 237771, 30104, 26066, 29835,
                231128, 236388, 112079, 1),
            intArrayOf(0, 2, 4, 6, 9, 11, 14, 15, 17, 19, 22, 26, 27, 30, 0))
        verify("𠀋hi 🌧️", longArrayOf(2, 235248, 457, 377, 345, 356, 544, 235248, 245753, 235969, 1),
            intArrayOf(0, 2, 2, 2, 2, 2, 4, 5, 7, 8, 0))
        assertEquals(399, requireNotNull(tokenizer.encode("hello ".repeat(397).trim())).ids.size)
        assertNull(tokenizer.encode("hello ".repeat(398).trim()))
        assertNull(tokenizer.encode("hello <mask> world"))
    }

    /** Local graph only. Synthetic examples and expected labels checked with the Python reference. */
    @Test
    fun `one graph restores four languages and never partially rewrites an oversized turn`() {
        val root = localFiles()
        val horizon = HorizonPunctuator(root.resolve("onnx/model_quantized.onnx"), root.resolve("tokenizer.json"))
        horizon.use {
            assertEquals("Hello, can you please call me?", it.punctuate("hello can you please call me"))
            assertEquals("你好，世界。今天怎么样？", it.punctuate("你好世界今天怎么样"))
            assertEquals("Saya akan pergi ke Kuala Lumpur esok.", it.punctuate("saya akan pergi ke kuala lumpur esok"))
            assertEquals("நாளை நாம் எப்போது சந்திக்கலாம்?", it.punctuate("நாளை நாம் எப்போது சந்திக்கலாம்"))
            assertEquals("Confirm at 10:30 for 1,200.50.", it.punctuate("confirm at 10:30 for 1,200.50"))
            assertEquals("   ", it.punctuate("   "))
            val long = "hello ".repeat(400) + "AB-3412"
            assertEquals(long, it.punctuate(long))
        }
        horizon.close()
        assertThrows(IllegalStateException::class.java) { horizon.punctuate("hello") }
    }

    private fun localFiles(): File {
        val root = System.getenv("KIKU_HF_EVAL")
        assumeTrue("Set KIKU_HF_EVAL to the local evaluation directory", !root.isNullOrBlank())
        return File(requireNotNull(root), "transcript-cleaners")
    }
}
