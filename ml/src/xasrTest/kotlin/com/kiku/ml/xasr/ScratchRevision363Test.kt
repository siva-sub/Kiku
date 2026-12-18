package com.kiku.ml.xasr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ScratchRevision363Test {
    @Test
    fun `a new hypothesis replaces an unfinished word without duplicating committed text`() {
        val stream = WordPreview363()
        val first = stream.update("the carr", "the ca")
        assertEquals("the", first.stable)
        assertEquals(" carr", first.draft)
        val second = stream.update("the cat sat", "the cat ")
        assertEquals("the cat", second.stable)
        assertEquals(" sat", second.draft)
        assertEquals("the cat sat", second.text)
        assertEquals(2, second.revision)
        assertEquals("the carr", first.text)
        assertEquals(false, first.final)
    }

    @Test
    fun `shortening and withdrawing a guess cannot erase an earlier word`() {
        val stream = WordPreview363()
        stream.update("we can carry on", "we ")
        assertEquals("we", stream.update("we ", "we ").stable)
        assertThrows(IllegalArgumentException::class.java) { stream.update("he said", "he ") }
        assertThrows(IllegalArgumentException::class.java) { stream.update("we say", "we may") }
        val end = stream.finish("we go")
        assertEquals("we go", end.stable)
        assertEquals("", end.draft)
        assertEquals(true, end.final)
        assertEquals(3, end.revision)
        assertThrows(IllegalStateException::class.java) { stream.update("we go now", "we ") }
        assertThrows(IllegalStateException::class.java) { stream.finish("we go") }
    }

    @Test
    fun `a boundary must be confirmed not merely guessed`() {
        val stream = WordPreview363()
        assertEquals("", stream.update("ice cream", "ice").stable)
        assertEquals("", stream.update("iced", "ice").stable)
        assertEquals("iced", stream.update("iced  tea", "iced ").stable)
        assertEquals("iced  tea", stream.finish("iced  tea").text)
    }

    @Test
    fun `nonspacing marks and Han text stay intact across independent streams`() {
        val first = WordPreview363()
        val second = WordPreview363()
        assertEquals("", first.update("க", "க").stable)
        assertEquals("你", second.update("你好中", "你好").stable)
        assertEquals("கா", first.update("கா go", "கா ").stable)
        assertEquals("你好", second.update("你好𠀀", "你好𠀀").stable)
        assertEquals("கா 中文", first.finish("கா 中文").text)
        assertEquals("你好𠀀", second.finish("你好𠀀").text)
    }

    @Test
    fun `empty drafts can be withdrawn and silence can finish`() {
        val stream = WordPreview363()
        stream.update("a", "")
        assertEquals("", stream.update("", "").text)
        assertEquals("", stream.finish("").text)
    }

    @Test
    fun `proof includes the boundary that made a word safe`() {
        val stream = WordPreview363()
        assertEquals("go", stream.update("go\u0085one", "go\u0085").stable)
        assertThrows(IllegalArgumentException::class.java) { stream.finish("gone") }
        assertEquals("go\u0085一", stream.update("go\u0085一〇", "go\u0085一〇").stable)
    }
}
