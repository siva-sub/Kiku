package com.kiku.pipeline.suggest

import com.kiku.core.Perspective
import com.kiku.core.SuggestionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Eligibility rules from ADR-0026: what may be said about whose claim, and how much harder a correction of the
 * owner has to work.
 */
class PerspectivePolicyTest {

    @Test
    fun `pushback is allowed on their claims and on the owner's, not on ambient topics`() {
        assertTrue(PerspectivePolicy.allows(Perspective.THEIR_CLAIM, SuggestionKind.PUSHBACK))
        assertTrue(PerspectivePolicy.allows(Perspective.MY_CLAIM, SuggestionKind.PUSHBACK))
        assertFalse(PerspectivePolicy.allows(Perspective.AMBIENT, SuggestionKind.PUSHBACK))
        assertFalse(PerspectivePolicy.allows(Perspective.ADDRESSED_TO_ME, SuggestionKind.PUSHBACK))
    }

    @Test
    fun `every perspective may surface and recall`() {
        Perspective.entries.forEach { perspective ->
            assertTrue("$perspective should surface", PerspectivePolicy.allows(perspective, SuggestionKind.SURFACE))
            assertTrue("$perspective should recall", PerspectivePolicy.allows(perspective, SuggestionKind.RECALL))
        }
    }

    @Test
    fun `correcting the owner costs fifteen points of confidence`() {
        assertEquals(0.15, PerspectivePolicy.thresholdBonus(Perspective.MY_CLAIM, SuggestionKind.PUSHBACK), 1e-9)
        assertEquals(0.0, PerspectivePolicy.thresholdBonus(Perspective.THEIR_CLAIM, SuggestionKind.PUSHBACK), 1e-9)
        assertEquals(0.0, PerspectivePolicy.thresholdBonus(Perspective.MY_CLAIM, SuggestionKind.SURFACE), 1e-9)
    }

    @Test
    fun `cooldowns are independent per perspective and normalise case and padding`() {
        val theirs = PerspectivePolicy.cooldownKey(Perspective.THEIR_CLAIM, "  Pricing floor ")
        val mine = PerspectivePolicy.cooldownKey(Perspective.MY_CLAIM, "  Pricing floor ")
        assertEquals(theirs, PerspectivePolicy.cooldownKey(Perspective.THEIR_CLAIM, "pricing floor"))
        assertNotEquals("the same angle on different sides is a different card", theirs, mine)
    }
}
