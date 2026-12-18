package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupGuardTest {

    @Test
    fun `accepts a retraction correction`() {
        val verdict = CleanupGuard.check("Let's ship it Thursday, no, Friday.", "Let's ship it Friday.")
        assertTrue(verdict.accepted)
    }

    @Test
    fun `rejects a lost email`() {
        val verdict = CleanupGuard.check(
            "Email me at sam at example dot com",
            "Email me at example.com"
        )
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects an email the guard cannot derive from the spoken words`() {
        // "sam at example dot com" has no protected token as written; the assembled address is a new token,
        // so the guard refuses the rewrite even though a human would accept the intent.
        val verdict = CleanupGuard.check("email sam at example dot com", "email sam@example.com")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects a changed number`() {
        val verdict = CleanupGuard.check("the total was $23,450", "the total was $2,345")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects an invented number`() {
        val verdict = CleanupGuard.check("we meet on Friday", "we meet on Friday at 3pm")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects a preamble`() {
        val verdict = CleanupGuard.check("hello there", "Sure! Here is the cleaned text: hello there")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects a summary`() {
        val long = (1..40).joinToString(" ") { "word$it" }
        val verdict = CleanupGuard.check(long, "word1 word2 word3")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects added bullets`() {
        val verdict = CleanupGuard.check("call the vendor and send the invoice", "- call the vendor\n- send the invoice")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects a changed quote`() {
        val verdict = CleanupGuard.check("""he said "we are done" twice""", """he said "we are finished" twice""")
        assertFalse(verdict.accepted)
    }

    @Test
    fun `rejects losing or duplicating a protected value already in the source`() {
        val source = "the two invoices show 12 and 12 on the same day"
        for (candidate in listOf(
            "the two invoices show 12 on the same day",
            "the two invoices show 12 and 12 and 12 on the same day"
        )) {
            val verdict = CleanupGuard.check(source, candidate)
            assertFalse(verdict.accepted)
            assertEquals(source, verdict.text)
        }
    }

    @Test
    fun `rejects reordering numbers and addresses`() {
        assertFalse(CleanupGuard.check("invoice 12 then invoice 34", "invoice 34 then invoice 12").accepted)
        assertFalse(CleanupGuard.check(
            "use sam@example.com before www.example.com/path",
            "use www.example.com/path before sam@example.com"
        ).accepted)
    }

    @Test
    fun `preserves URL spelling and signed amounts exactly`() {
        assertFalse(CleanupGuard.check("see https://example.com/Ab", "see https://example.com/ab").accepted)
        assertFalse(CleanupGuard.check("the balance is -42 today", "the balance is 42 today").accepted)
        assertFalse(CleanupGuard.check("use item R2-D2 today", "use item C2-D2 today").accepted)
        assertFalse(CleanupGuard.check("there were ௨௫ items", "there were ௨௬ items").accepted)
    }

    @Test
    fun `permits ordinary punctuation outside protected values`() {
        val source = "quote 25,000 and email sam@example.com"
        assertTrue(CleanupGuard.check(source, "Quote 25,000, and email sam@example.com.").accepted)
    }

    @Test
    fun `protects the order and count of quotes including relative to numbers`() {
        assertFalse(CleanupGuard.check("say ‘first’ then ‘last’", "say ‘last’ then ‘first’").accepted)
        assertFalse(CleanupGuard.check("say \"yes\" and \"yes\" again", "say \"yes\" again").accepted)
        assertFalse(CleanupGuard.check("say \"yes\" again", "say \"yes\" and \"yes\" again").accepted)
        assertFalse(CleanupGuard.check("say \"yes\" at 12", "at 12 say \"yes\"").accepted)
    }

    @Test
    fun `protects single quotes backticks long quotes and an unfinished explicit quote`() {
        for ((quote, changed) in listOf(
            "'it doesn't work'" to "'it does work'",
            "‘it doesn’t work’" to "‘it does work’",
            "`run this now`" to "`run that now`",
            "«pas maintenant»" to "«dès maintenant»",
            "\"${"a ".repeat(210)}now\"" to "\"${"a ".repeat(210)}later\"",
            "“she said “um” again" to "“she said “um” once"
        )) {
            assertFalse(CleanupGuard.check("we heard $quote", "we heard $changed").accepted)
        }
    }

    @Test
    fun `retains trailing whitespace inside an unfinished quote`() {
        val source = "he said \"um    "
        val verdict = CleanupGuard.check(source, "He said \"um    ")
        assertTrue(verdict.accepted)
        assertEquals("He said \"um    ", verdict.text)
    }

    @Test
    fun `does not mistake contractions and possessives for quotes`() {
        assertTrue(CleanupGuard.check(
            "don't tell the cats' owner Thursday, no, Friday.", "Don't tell the cats' owner Friday."
        ).accepted)
        assertTrue(CleanupGuard.check(
            "don’t tell the cats’ owner Thursday, no, Friday.", "Don’t tell the cats’ owner Friday."
        ).accepted)
    }

    @Test
    fun `preserves mixed-script words and order but allows case and punctuation`() {
        val source = "we meet தமிழ் then tomorrow"
        assertTrue(CleanupGuard.check(source, "We meet தமிழ், then tomorrow.").accepted)
        for (candidate in listOf(
            "we meet தமிழ then tomorrow",
            "we meet Tamil then tomorrow",
            "we meet tomorrow then தமிழ்",
            "we meet தமிழ் then today"
        )) {
            assertFalse(CleanupGuard.check(source, candidate).accepted)
        }
        assertFalse(CleanupGuard.check("தமிழ்", "Tamil").accepted)
    }

    @Test
    fun `accepts an unchanged no-op`() {
        val verdict = CleanupGuard.check("nothing to fix here.", "nothing to fix here.")
        assertTrue(verdict.accepted)
        assertEquals("nothing to fix here.", verdict.text)
    }

    @Test
    fun `a blank candidate is rejected`() {
        assertFalse(CleanupGuard.check("some words", "   ").accepted)
    }
}
