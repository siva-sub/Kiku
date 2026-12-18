package com.kiku.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The post-capture foreground hold is the interval between the last recorded sample and the last derived artefact.
 * These tests model record -> stop -> processing -> finish -> record without Android, because the service must not
 * keep a microphone type or lose a newer session's hold when a stale caller releases the previous one.
 */
class CaptureProcessingPolicyTest {

    private val policy = CaptureProcessingPolicy()

    private fun start(sessionId: String) = policy.startSession(sessionId)

    private fun hold(sessionId: String, message: String = "Refining meeting") =
        policy.keepProcessing(sessionId, enabled = true, message = message)

    private fun release(sessionId: String) = policy.keepProcessing(sessionId, enabled = false, message = "")

    @Test
    fun `record stop processing finish record keeps only the newest hold`() {
        start("first")
        assertEquals(ProcessingAction.Stored, hold("first"))
        assertEquals(ProcessingAction.Show("Refining meeting"), policy.finishSession("first", processed = true))

        start("second")
        assertEquals(ProcessingAction.Stored, hold("second", "Naming the meeting"))
        assertNull("a stale first session released the second session's hold", release("first"))
        assertEquals(
            ProcessingAction.Show("Naming the meeting"),
            policy.finishSession("second", processed = true)
        )
        assertEquals(ProcessingAction.Release, release("second"))
    }

    @Test
    fun `a stale release while a newer recording is active does not release the service`() {
        start("old")
        hold("old")
        policy.finishSession("old", processed = true)
        start("new")

        assertEquals(ProcessingAction.Stored, release("old"))
        assertEquals(ProcessingAction.Stored, hold("new"))
        assertEquals(ProcessingAction.Show("Refining meeting"), policy.finishSession("new", processed = true))
    }

    @Test
    fun `a retained session survives capture stop and is released explicitly`() {
        start("meeting")
        assertEquals(ProcessingAction.Stored, hold("meeting"))
        assertEquals(ProcessingAction.Show("Refining meeting"), policy.finishSession("meeting", processed = true))
        assertEquals(ProcessingAction.Release, release("meeting"))
    }

    @Test
    fun `a stopped recording that still produced a result retains its hold`() {
        start("noisy-call")
        hold("noisy-call")
        assertEquals(ProcessingAction.Show("Refining meeting"), policy.finishSession("noisy-call", processed = true))
    }

    @Test
    fun `a terminal without a capture result drops the hold instead of keeping the service`() {
        start("cancelled")
        hold("cancelled")
        assertEquals(ProcessingAction.Release, policy.finishSession("cancelled", processed = false))
        assertNull("the failed session could still release", release("cancelled"))

        start("failed")
        hold("failed")
        assertEquals(ProcessingAction.Release, policy.finishSession("failed", processed = false))
    }

    @Test
    fun `post-processing messages can change only for the session that owns the hold`() {
        start("meeting")
        hold("meeting")
        policy.finishSession("meeting", processed = true)

        assertEquals(ProcessingAction.Show("Transcribing"), hold("meeting", "Transcribing"))
        assertNull("another session could create a processing hold", hold("other"))
    }

    @Test
    fun `an unknown terminal releases the only hold`() {
        start("meeting")
        hold("meeting")
        assertEquals(ProcessingAction.Release, policy.finishSession(null, processed = true))
        assertNull(release("meeting"))
    }
}
