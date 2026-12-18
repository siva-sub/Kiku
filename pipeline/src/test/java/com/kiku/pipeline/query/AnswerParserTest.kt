package com.kiku.pipeline.query

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0023's grounding contract is enforced by the parser, not trusted to the model. */
class AnswerParserTest {

    private val chunks = setOf("c1", "c2")
    private val utterances = setOf("u1", "u2")

    @Test
    fun `the external contract keeps ADR-0023's three intents`() {
        assertEquals(3, QueryIntent.entries.size)
    }

    @Test
    fun `a cited answer parses`() {
        val parsed = AnswerParser.parse(
            "STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1,c2\nUTTERANCES\tu1",
            chunks,
            utterances
        ) as AnswerParser.Parsed.Answered

        assertEquals("Enterprise starts at 40 seats.", parsed.text)
        assertEquals(listOf("c1", "c2"), parsed.citedChunkIds)
        assertEquals(listOf("u1"), parsed.citedUtteranceIds)
    }

    @Test
    fun `a colon-separated answer is accepted`() {
        val parsed = AnswerParser.parse(
            "STATUS: answered\nANSWER: Enterprise starts at 40 seats.\nCITES: c1",
            chunks,
            utterances
        )
        assertTrue(parsed is AnswerParser.Parsed.Answered)
    }

    @Test
    fun `an uncited answer is rejected`() {
        assertMalformed("STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\t")
    }

    @Test
    fun `a citation outside the evidence set is rejected`() {
        assertMalformed("STATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc9")
    }

    @Test
    fun `an utterance outside the window is rejected`() {
        assertMalformed("STATUS\tanswered\nANSWER\tThey said it.\nCITES\tc1\nUTTERANCES\tu9")
    }

    @Test
    fun `prose before the contract is rejected`() {
        assertMalformed("Here is my answer:\nSTATUS\tanswered\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1")
    }

    @Test
    fun `an unknown status is rejected`() {
        assertMalformed("STATUS\tmaybe\nANSWER\tEnterprise starts at 40 seats.\nCITES\tc1")
    }

    @Test
    fun `insufficient carries the nearest passages`() {
        val parsed = AnswerParser.parse(
            "STATUS\tinsufficient\nANSWER\tThe notes do not mention the SSO date.\nNEAREST\tc2",
            chunks,
            utterances
        ) as AnswerParser.Parsed.Insufficient

        assertEquals(listOf("c2"), parsed.nearestChunkIds)
        assertTrue(parsed.reason.contains("SSO"))
    }

    @Test
    fun `pushback disagreement must cite known chunks`() {
        assertMalformed("STATUS\tanswered\nANSWER\tNo.\nCITES\tc1\nDISAGREES\tc9")
    }

    @Test
    fun `an empty output is malformed`() {
        assertMalformed("")
    }

    private fun assertMalformed(raw: String) {
        val parsed = AnswerParser.parse(raw, chunks, utterances)
        assertTrue("expected malformed, got $parsed", parsed is AnswerParser.Parsed.Malformed)
    }
}
