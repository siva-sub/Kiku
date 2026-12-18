package com.kiku.pipeline.suggest

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0016/0026: conversation state is maintained locally so the title and gate cost no model calls. */
class ConversationStateTrackerTest {

    @Test
    fun `a topic word updates the current topic`() {
        val tracker = ConversationStateTracker()
        val state = tracker.onUtterance(utterance("u1", "the pricing floor is moving", Stream.THEM))

        assertTrue("expected a pricing topic, got '${state.currentTopic}'", state.currentTopic.contains("Pricing"))
    }

    @Test
    fun `questions, tensions, decisions and goals are collected with bounds`() {
        val tracker = ConversationStateTracker()
        tracker.onUtterance(utterance("u1", "should we renew the enterprise plan?", Stream.THEM))
        tracker.onUtterance(utterance("u2", "I think the renewal is too expensive", Stream.THEM))
        tracker.onUtterance(utterance("u3", "let's go with the 40-seat tier", Stream.ME))
        tracker.onUtterance(utterance("u4", "we need the SSO timeline", Stream.THEM))

        val state = tracker.state
        assertEquals(1, state.openQuestions.size)
        assertEquals(1, state.activeTensions.size)
        assertEquals(1, state.recentDecisions.size)
        assertEquals(1, state.themGoals.size)
        assertTrue(state.shortSummary.contains("40-seat"))
    }

    @Test
    fun `angles are recorded once and stay bounded`() {
        val tracker = ConversationStateTracker()
        repeat(10) { tracker.recordAngle("angle $it") }
        tracker.recordAngle("angle 9")

        assertEquals(8, tracker.state.recentAngles.size)
        assertEquals("angle 9", tracker.state.recentAngles.last())
    }

    @Test
    fun `reset clears the state`() {
        val tracker = ConversationStateTracker()
        tracker.onUtterance(utterance("u1", "pricing question?", Stream.THEM))
        tracker.reset()

        assertEquals("", tracker.state.currentTopic)
        assertTrue(tracker.state.openQuestions.isEmpty())
        assertEquals(null, tracker.state.processedThroughUtteranceId)
    }

    private fun utterance(id: String, text: String, stream: Stream): Utterance = Utterance(
        id = id,
        sessionId = "s1",
        stream = stream,
        speaker = if (stream == Stream.ME) SpeakerLabel.You else SpeakerLabel.Them,
        text = text,
        cleanupStatus = CleanupStatus.PENDING,
        startMs = 0,
        endMs = 1_000
    )
}
