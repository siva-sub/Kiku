package com.kiku.pipeline.query

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerPromptTest {
    private val evidence = "Security blocked release until an external audit is signed. The auditor needs seven days."

    @Test fun followUpImperativesDoNotLookLikeInventedAssignees() {
        assertTrue(AnswerGrounding.check("Clarify who owns getting the external audit signed.", evidence).grounded)
        assertTrue(AnswerGrounding.check("Before committing, clarify who owns sign-off.", evidence).grounded)
        assertFalse(AnswerGrounding.check("Ask Mira about the audit.", evidence).grounded)
        assertFalse(AnswerGrounding.check("Mira owns the audit.", evidence).grounded)
        assertFalse(AnswerGrounding.check("Clarify if we can ship in 3 days.", evidence).grounded)
    }
}
