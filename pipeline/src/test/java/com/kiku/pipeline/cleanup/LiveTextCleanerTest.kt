package com.kiku.pipeline.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0018's live cleaner: deterministic, meaning-preserving, and protective of quotes, names and numbers. */
class LiveTextCleanerTest {
    @Test
    fun `fillers surrounded by word boundaries are removed`() {
        val result = LiveTextCleaner.clean("um, we should ask Ana about the renewal")
        assertEquals("We should ask Ana about the renewal.", result.text)
        assertEquals(1, result.fillersRemoved)
    }

    @Test
    fun `i mean it is a sentence, not a filler`() {
        val result = LiveTextCleaner.clean("I mean it when I say the renewal matters")
        assertTrue(result.text.contains("I mean it"))
        assertEquals(0, result.fillersRemoved)
    }

    @Test
    fun `you know is removed only when it is a filler`() {
        val result = LiveTextCleaner.clean("you know, the pricing changed")
        assertEquals("The pricing changed.", result.text)
    }

    @Test
    fun `quoted speech is never rewritten`() {
        val result = LiveTextCleaner.clean("""He said "uh, we ship 40 units" and left""")
        assertTrue(result.text.contains("\"uh, we ship 40 units\""))
        assertEquals(0, result.fillersRemoved)
    }

    @Test
    fun `a quoted ending still gets a terminal stop outside the quote`() {
        assertEquals("""He said "hello".""", LiveTextCleaner.clean("""He said "hello"""").text)
    }

    @Test
    fun `a segment that is only a filler is left alone`() {
        val result = LiveTextCleaner.clean("Um.")
        assertEquals("Um.", result.text)
        assertFalse(result.changed)
    }

    @Test
    fun `single-quoted speech is protected without catching apostrophes`() {
        val result = LiveTextCleaner.clean("she said 'uh, we ship 40 units' and don't argue")
        assertTrue(result.text.contains("'uh, we ship 40 units'"))
        assertTrue(result.text.contains("don't"))
    }

    @Test
    fun `a hyphenated word is not mistaken for a filler`() {
        val result = LiveTextCleaner.clean("uh-huh, that is right")
        assertTrue(result.text.startsWith("Uh-huh"))
    }

    @Test
    fun `numbers, product codes and names are unchanged`() {
        val input = "um, Ana said SKU-4417 costs 40 dollars in Q3"
        val result = LiveTextCleaner.clean(input)
        assertTrue(result.text.contains("Ana"))
        assertTrue(result.text.contains("SKU-4417"))
        assertTrue(result.text.contains("40 dollars"))
        assertTrue(result.text.contains("Q3"))
    }

    @Test
    fun `lone i is capitalised but words are not otherwise rewritten`() {
        val result = LiveTextCleaner.clean("i think the iPhone SKU-4417 is fine")
        assertTrue(result.text.startsWith("I think"))
        assertTrue(result.text.contains("iPhone"))
    }

    @Test
    fun `terminal punctuation is inserted only when missing`() {
        assertEquals("We ship today.", LiveTextCleaner.clean("we ship today").text)
        assertEquals("We ship today!", LiveTextCleaner.clean("we ship today!").text)
        assertEquals("Why?", LiveTextCleaner.clean("why?").text)
    }

    @Test
    fun `sentence starts after terminal punctuation are capitalised`() {
        val result = LiveTextCleaner.clean("we ship today. then we call ana")
        assertEquals("We ship today. Then we call ana.", result.text)
    }

    @Test
    fun `grouped amounts and times stay written together while prose is spaced`() {
        val input = "um the total was \$23,450  at 10:30,then we paid"
        assertEquals("The total was \$23,450 at 10:30, then we paid.", LiveTextCleaner.clean(input).text)
    }

    @Test
    fun `punctuation and capitalization cannot alter an address or Tamil text`() {
        val input = "வணக்கம் see https://example.com:8443/um/i?q=a,b or i.am@example.com?"
        assertEquals(input, LiveTextCleaner.clean(input).text)
    }

    @Test
    fun `shared opaque boundary prevents loss before batch cleanup`() {
        for (input in listOf("he said «um, i mean exactly 2» and waited", "he said “um unfinished  ")) {
            val result = LiveTextCleaner.clean(input)
            assertEquals(input, result.text)
            assertFalse(result.changed)
            assertEquals(0, result.fillersRemoved)
        }
    }

    @Test
    fun `mixed script does not let live English filler rules remove neighbors`() {
        val input = "um நான் you know keep these words"
        val result = LiveTextCleaner.clean(input)
        assertEquals(input, result.text)
        assertEquals(0, result.fillersRemoved)
    }

    @Test
    fun `a malformed synthetic placeholder is never interpreted as an opaque token`() {
        val input = "surface \u00010\u0001 raw"
        assertEquals(input, LiveTextCleaner.clean(input).text)
    }

    @Test
    fun `a blank segment stays blank`() {
        assertEquals("", LiveTextCleaner.clean("   ").text)
    }
}
