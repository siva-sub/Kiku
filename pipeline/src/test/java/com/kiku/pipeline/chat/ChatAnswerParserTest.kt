package com.kiku.pipeline.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model may only cite an id the frozen request supplied; anything else rejects the whole answer. */
class ChatAnswerParserTest {

    private val allowed = setOf("t:m1:a", "n:m1:b")

    @Test
    fun `an answered contract keeps its text and validated citations`() {
        val parsed = ChatAnswerParser.parse(
            "STATUS\tanswered\nANSWER\tWe launch in May.\nCITES\tt:m1:a",
            allowed
        )

        val answer = parsed as ChatParsed.Answered
        assertEquals("We launch in May.", answer.text)
        assertEquals(listOf("t:m1:a"), answer.citationIds)
    }

    @Test
    fun `an unknown citation id rejects the answer`() {
        val parsed = ChatAnswerParser.parse(
            "STATUS\tanswered\nANSWER\tA confident claim.\nCITES\tt:m9:invented",
            allowed
        )

        assertTrue(parsed is ChatParsed.Malformed)
        assertEquals(ChatParseReason.UNKNOWN_CITATION, (parsed as ChatParsed.Malformed).reason)
    }

    @Test
    fun `an answer with no citation rejects the answer`() {
        val parsed = ChatAnswerParser.parse("STATUS\tanswered\nANSWER\tNo proof.", allowed)

        assertTrue(parsed is ChatParsed.Malformed)
        assertEquals(ChatParseReason.NO_CITATION, (parsed as ChatParsed.Malformed).reason)
    }

    @Test
    fun `an insufficient contract validates nearest ids and does not need an answer`() {
        val parsed = ChatAnswerParser.parse(
            "STATUS\tinsufficient\nNEAREST\tn:m1:b, t:m1:a",
            allowed
        )

        val insufficient = parsed as ChatParsed.Insufficient
        assertEquals(listOf("n:m1:b", "t:m1:a"), insufficient.nearestCitationIds)
    }

    @Test
    fun `an insufficient contract with an unknown nearest id is rejected`() {
        val parsed = ChatAnswerParser.parse("STATUS\tinsufficient\nNEAREST\tt:m9:x", allowed)

        assertTrue(parsed is ChatParsed.Malformed)
        assertEquals(ChatParseReason.UNKNOWN_CITATION, (parsed as ChatParsed.Malformed).reason)
    }

    @Test
    fun `model prose outside the contract is rejected`() {
        val parsed = ChatAnswerParser.parse("I think the launch is in May.", allowed)

        assertTrue(parsed is ChatParsed.Malformed)
        assertEquals(ChatParseReason.NOT_CONTRACT, (parsed as ChatParsed.Malformed).reason)
    }

    @Test
    fun `a duplicate field is rejected rather than resolved by guessing`() {
        val parsed = ChatAnswerParser.parse(
            "STATUS\tanswered\nANSWER\tOne.\nANSWER\tTwo.\nCITES\tt:m1:a",
            allowed
        )

        assertTrue(parsed is ChatParsed.Malformed)
        assertEquals(ChatParseReason.NOT_CONTRACT, (parsed as ChatParsed.Malformed).reason)
    }

    @Test
    fun `an empty answer is rejected`() {
        val parsed = ChatAnswerParser.parse("STATUS\tanswered\nANSWER\t\nCITES\tt:m1:a", allowed)

        assertTrue(parsed is ChatParsed.Malformed)
        assertEquals(ChatParseReason.MISSING_ANSWER, (parsed as ChatParsed.Malformed).reason)
    }
}
