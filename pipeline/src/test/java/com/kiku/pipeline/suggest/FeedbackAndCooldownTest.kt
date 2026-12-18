package com.kiku.pipeline.suggest

import com.kiku.core.Perspective
import com.kiku.core.SuggestionFeedback
import com.kiku.core.Verbosity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0008 feedback and ADR-0026 per-perspective cooldowns. */
class FeedbackAndCooldownTest {

    @Test
    fun `not helpful raises that source's threshold and is recorded`() {
        val policy = FeedbackPolicy()
        assertEquals(0.0, policy.thresholdBonus("pricing.md"), 0.0)

        policy.onFeedback("s1", "pricing.md", SuggestionFeedback.NOT_HELPFUL, atMs = 10)
        assertEquals(0.10, policy.thresholdBonus("pricing.md"), 0.0001)
        assertEquals(1, policy.records.size)
        assertEquals("pricing.md", policy.records.first().sourceFile)

        policy.onFeedback("s2", "pricing.md", SuggestionFeedback.NOT_HELPFUL, atMs = 20)
        assertEquals(0.20, policy.thresholdBonus("pricing.md"), 0.0001)
    }

    @Test
    fun `helpful and dismissed do not raise a threshold`() {
        val policy = FeedbackPolicy()
        policy.onFeedback("s1", "pricing.md", SuggestionFeedback.HELPFUL, atMs = 10)
        policy.onFeedback("s2", "pricing.md", SuggestionFeedback.DISMISSED, atMs = 20)
        assertEquals(0.0, policy.thresholdBonus("pricing.md"), 0.0)
    }

    @Test
    fun `the raise is capped so a source cannot become permanently silent`() {
        val policy = FeedbackPolicy()
        repeat(10) { policy.onFeedback("s$it", "pricing.md", SuggestionFeedback.NOT_HELPFUL, atMs = it.toLong()) }
        assertEquals(0.30, policy.thresholdBonus("pricing.md"), 0.0001)
    }

    @Test
    fun `cooldown is per perspective and angle`() {
        val tracker = CooldownTracker()
        tracker.record(Perspective.THEIR_CLAIM, "renewal risk", atMs = 1_000)

        assertFalse(tracker.canShow(Perspective.THEIR_CLAIM, "renewal risk", Verbosity.EAGER, atMs = 2_000))
        assertTrue(
            "a fresh angle in the same perspective must not be blocked",
            tracker.canShow(Perspective.THEIR_CLAIM, "pricing floor", Verbosity.EAGER, atMs = 2_000)
        )
        assertTrue(
            "a different perspective is a different conversation beat",
            tracker.canShow(Perspective.AMBIENT, "renewal risk", Verbosity.EAGER, atMs = 2_000)
        )
    }

    @Test
    fun `quiet verbosity has the longest cooldown`() {
        val tracker = CooldownTracker()
        tracker.record(Perspective.AMBIENT, "pricing", atMs = 0)
        assertTrue(tracker.canShow(Perspective.AMBIENT, "pricing", Verbosity.EAGER, atMs = 16_000))
        assertFalse(tracker.canShow(Perspective.AMBIENT, "pricing", Verbosity.BALANCED, atMs = 16_000))
        assertTrue(tracker.canShow(Perspective.AMBIENT, "pricing", Verbosity.QUIET, atMs = 91_000))
    }
}
