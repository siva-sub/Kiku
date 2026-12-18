package com.kiku.pipeline.suggest

import com.kiku.core.Evidence
import com.kiku.core.SuggestionKind
import com.kiku.core.TriggerKind
import com.kiku.core.Verbosity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gate decides whether the suggestion feature is bearable, so it is tested as a pure function (ADR-0008,
 * ADR-0023): every axis, the cooldown, repeated angles, and the one bypass the reader is allowed to invoke.
 */
class SurfacingGateTest {

    private val gate = SurfacingGate()
    private val evidence = listOf(Evidence("kb.md", "Pricing > Tiers", "Enterprise starts at 40 seats.", 0.81))
    private val strong = AxisScores(relevance = 0.9, helpfulness = 0.85, timing = 0.88, novelty = 0.8)

    @Test
    fun `a strong suggestion surfaces`() {
        val decision = gate.decide(
            strong, evidence, TriggerKind.QUESTION, emptyList(), "pricing floor",
            msSinceLastShown = null, verbosity = Verbosity.BALANCED
        )
        assertTrue(decision.reason, decision.shouldSurface)
    }

    @Test
    fun `no evidence is rejected even when the reader asked`() {
        val decision = gate.decide(
            strong, emptyList(), TriggerKind.QUESTION, emptyList(), "pricing floor",
            msSinceLastShown = null, verbosity = Verbosity.BALANCED, bypass = true
        )
        assertFalse(decision.shouldSurface)
        assertTrue(decision.reason.contains("no evidence"))
    }

    @Test
    fun `bypass ignores cooldown and novelty because the reader asked`() {
        val decision = gate.decide(
            AxisScores(0.4, 0.4, 0.1, 0.05), evidence, TriggerKind.QUESTION,
            recentAngles = listOf("pricing floor"), candidateAngle = "pricing floor",
            msSinceLastShown = 0L, verbosity = Verbosity.QUIET, bypass = true
        )
        assertTrue(decision.reason, decision.shouldSurface)
        assertTrue(decision.reason.contains("bypassed"))
    }

    @Test
    fun `a single weak axis rejects, and names itself`() {
        val decision = gate.decide(
            AxisScores(relevance = 0.9, helpfulness = 0.9, timing = 0.2, novelty = 0.9),
            evidence, TriggerKind.CLAIM, emptyList(), "renewal risk",
            msSinceLastShown = null, verbosity = Verbosity.BALANCED
        )
        assertFalse(decision.shouldSurface)
        assertTrue("should blame timing, was: ${decision.reason}", decision.reason.contains("timing"))
    }

    @Test
    fun `repeated angle is reported as repetition, before cooldown`() {
        val decision = gate.decide(
            strong, evidence, TriggerKind.TOPIC, recentAngles = listOf("pricing floor"),
            candidateAngle = "pricing floor", msSinceLastShown = 1_000L, verbosity = Verbosity.BALANCED
        )
        assertFalse(decision.shouldSurface)
        assertTrue("expected repetition, was: ${decision.reason}", decision.reason.contains("angle already shown"))
    }

    @Test
    fun `cooldown rejects a fresh angle that arrives too soon`() {
        val decision = gate.decide(
            strong, evidence, TriggerKind.QUESTION, emptyList(), "onboarding cost",
            msSinceLastShown = 5_000L, verbosity = Verbosity.QUIET
        )
        assertFalse(decision.shouldSurface)
        assertTrue(decision.reason.contains("cooldown"))
    }

    @Test
    fun `verbosity scales the bar`() {
        // Base threshold is 0.55: EAGER scales it to 0.385 and QUIET leaves it at 0.55, so 0.50 passes eager
        // and fails quiet. (0.62 would clear both — the first version of this test asserted the opposite.)
        val middling = AxisScores(0.50, 0.50, 0.50, 0.50)
        val eager = gate.decide(
            middling, evidence, TriggerKind.QUESTION, emptyList(), "a",
            msSinceLastShown = null, verbosity = Verbosity.EAGER
        )
        val quiet = gate.decide(
            middling, evidence, TriggerKind.QUESTION, emptyList(), "b",
            msSinceLastShown = null, verbosity = Verbosity.QUIET
        )
        assertTrue(eager.reason, eager.shouldSurface)
        assertFalse(quiet.reason, quiet.shouldSurface)
    }

    @Test
    fun `every rejection carries a reason`() {
        val decision = gate.decide(
            AxisScores(0.1, 0.1, 0.1, 0.1), evidence, TriggerKind.CLAIM, emptyList(), "x",
            msSinceLastShown = null, verbosity = Verbosity.BALANCED
        )
        assertFalse(decision.shouldSurface)
        assertTrue(decision.reason.isNotBlank())
    }
}
