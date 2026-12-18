package com.kiku.pipeline.transcript

import org.junit.Assert.assertEquals
import org.junit.Test

class WerScoreTest {

    @Test
    fun `identical text is zero`() {
        val report = WerScore.score("We shipped the build.", "we shipped the build")
        assertEquals(0.0, report.wer, 1e-9)
        assertEquals(3, report.referenceWords - 1)
    }

    @Test
    fun `one wrong word is one substitution`() {
        val report = WerScore.score("we shipped the build", "we shipped a build")
        assertEquals(1, report.substitutions)
        assertEquals(0, report.deletions)
        assertEquals(0, report.insertions)
        assertEquals(0.25, report.wer, 1e-9)
    }

    @Test
    fun `a missing word is a deletion and an extra word an insertion`() {
        val missing = WerScore.score("we shipped the build", "we shipped build")
        assertEquals(1, missing.deletions)
        val extra = WerScore.score("we shipped the build", "we shipped the final build")
        assertEquals(1, extra.insertions)
    }

    @Test
    fun `normalisation strips case and punctuation`() {
        assertEquals(listOf("hello", "world"), WerScore.tokens("Hello, WORLD!"))
        assertEquals(listOf("Hello", "WORLD"), WerScore.tokens("Hello, WORLD!", normalize = false).map { it.trim(',', '!') })
    }

    @Test
    fun `an empty reference with speech is a full error`() {
        assertEquals(1.0, WerScore.score("", "something was said").wer, 1e-9)
        assertEquals(0.0, WerScore.score("", "").wer, 1e-9)
    }
}
