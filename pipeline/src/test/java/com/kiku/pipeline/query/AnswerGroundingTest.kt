package com.kiku.pipeline.query

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerGroundingTest {

    @Test
    fun `numbers must appear in the cited passage`() {
        assertTrue(AnswerGrounding.check(
            "The budget is 23,450 dollars and the review is Friday.",
            "Sam: the budget is 23,450 dollars; Ana: review Friday"
        ).grounded)
        val verdict = AnswerGrounding.check(
            "The design review is owned by Sam.",
            "We discussed the budget and the vendor renewal."
        )
        assertFalse(verdict.grounded)
        assertTrue(verdict.unsupported.contains("Sam"))
    }

    @Test
    fun `an invented number is rejected even when the names are cited`() {
        val verdict = AnswerGrounding.check("Sam confirmed 118 thousand.", "Sam confirmed the spend.")
        assertFalse(verdict.grounded)
        assertTrue(verdict.unsupported.contains("118"))
    }

    @Test
    fun `sentence starts and parser vocabulary are not treated as names`() {
        assertTrue(AnswerGrounding.check(
            "Answered: the plan is approved.",
            "the plan is approved"
        ).grounded)
    }
}
