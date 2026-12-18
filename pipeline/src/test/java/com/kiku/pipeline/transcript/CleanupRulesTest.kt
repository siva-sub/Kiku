package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Test

class CleanupRulesTest {

    @Test
    fun `removes a filler together with its trailing comma`() {
        assertEquals("Well, I think so", CleanupRules.filterFillers("Well, uhm, I think so"))
    }

    @Test
    fun `removes a leading filler and collapses the space it leaves`() {
        assertEquals("I think so", CleanupRules.filterFillers("um I think so"))
    }

    @Test
    fun `an empty custom list disables filtering`() {
        assertEquals("um, hello", CleanupRules.filterFillers("um, hello", "en", emptyList()))
    }

    @Test
    fun `a filler in one language is not removed from another`() {
        // "um" is an English filler and a Portuguese article; the Portuguese list deliberately omits it.
        assertEquals("um, um", CleanupRules.filterFillers("um, um", "pt-BR"))
    }

    @Test
    fun `a run of three identical words collapses to the first, keeping its case`() {
        assertEquals("No", CleanupRules.collapseStutter("No NO no NO no"))
    }

    @Test
    fun `two repetitions are emphasis, not a stutter`() {
        assertEquals("very very good", CleanupRules.collapseStutter("very very good"))
        assertEquals("no no is fine", CleanupRules.collapseStutter("no no is fine"))
    }

    @Test
    fun `non-alphabetic runs survive`() {
        assertEquals("1 1 1", CleanupRules.collapseStutter("1 1 1"))
        assertEquals("-- -- --", CleanupRules.collapseStutter("-- -- --"))
    }

    @Test
    fun `restores a split product name through the phonetic gate`() {
        assertEquals(
            "we met ChargeBee today",
            CleanupRules.correctVocabulary("we met Charge B today", listOf("ChargeBee"))
        )
    }

    @Test
    fun `restores a spelled-out acronym`() {
        assertEquals(
            "ChatGPT is useful",
            CleanupRules.correctVocabulary("Chat G P T is useful", listOf("ChatGPT"))
        )
    }

    @Test
    fun `keeps the sentence punctuation around the replacement`() {
        assertEquals(
            "Call ChargeBee.",
            CleanupRules.correctVocabulary("Call Charge B.", listOf("ChargeBee"))
        )
    }

    @Test
    fun `leaves unrelated words alone`() {
        val text = "the cat sat on the mat"
        assertEquals(text, CleanupRules.correctVocabulary(text, listOf("dog")))
    }

    @Test
    fun `clean runs both stages only when configured`() {
        val config = CleanupRules.Config(
            language = "en",
            vocabulary = listOf("ChargeBee")
        )
        assertEquals(
            "ChargeBee shipped it",
            CleanupRules.clean("uh Charge B shipped it", config)
        )
    }

    @Test
    fun `fillers stutters and whitespace inside quotes are preserved verbatim`() {
        val source = "uh he said ‘um,   no no no, it doesn’t work’   and uh left"
        assertEquals("he said ‘um,   no no no, it doesn’t work’ and left", CleanupRules.filterFillers(source))
        assertEquals("no 'go   go go' yes", CleanupRules.collapseStutter("no no no 'go   go go' yes yes yes"))
        assertEquals("said \"um    no  ", CleanupRules.filterFillers("uh said \"um    no  "))
    }

    @Test
    fun `vocabulary correction never edits or crosses a quote`() {
        val config = CleanupRules.Config(vocabulary = listOf("ChargeBee", "ChatGPT"))
        assertEquals(
            "he said \"Charge B and Chat G P T\" about ChargeBee",
            CleanupRules.clean("uh he said \"Charge B and Chat G P T\" about Charge B", config)
        )
        assertEquals("Chat 'G' P T", CleanupRules.correctVocabulary("Chat 'G' P T", listOf("ChatGPT")))
        assertEquals("he said ‘go   now’", CleanupRules.correctVocabulary("he said ‘go   now’", listOf("GPT")))
    }

    @Test
    fun `rules do not edit protected addresses or identifiers`() {
        val config = CleanupRules.Config(vocabulary = listOf("R2D3"))
        val source = "uh email um@example.com about R2D2 at https://example.com/um"
        assertEquals("email um@example.com about R2D2 at https://example.com/um", CleanupRules.clean(source, config))
    }

    @Test
    fun `rules leave mixed-script words and apparent fillers alone`() {
        val config = CleanupRules.Config(vocabulary = listOf("ChargeBee"))
        val source = "um   say தமிழ் தமிழ் தமிழ் about Charge B"
        assertEquals("um say தமிழ் தமிழ் தமிழ் about Charge B", CleanupRules.clean(source, config))
        assertEquals(source, CleanupRules.correctVocabulary(source, config.vocabulary))
    }

    @Test
    fun `blank input is returned unchanged`() {
        assertEquals("", CleanupRules.clean(""))
        assertEquals("   ", CleanupRules.clean("   "))
    }
}
