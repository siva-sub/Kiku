package com.kiku.pipeline.meeting

import org.junit.Assert.*
import org.junit.Test

class MeetingPromptPolicyTest {
    @Test fun `audio plus known foreground meeting app yields one prompt not a recording command`() {
        val policy = MeetingPromptPolicy()
        val signal = MeetingSignal("com.google.android.apps.meetings", true, true)
        assertNotNull(policy.evaluate(signal, 1_000))
        assertNull(policy.evaluate(signal, 2_000))
    }
    @Test fun `locked device and already active Kiku session suppress prompts`() {
        val policy = MeetingPromptPolicy()
        assertNull(policy.evaluate(MeetingSignal("com.microsoft.teams", true, false), 0))
        assertNull(policy.evaluate(MeetingSignal("com.microsoft.teams", true, true, kikuRecording = true), 0))
    }
    @Test fun `not a meeting suppresses that package but not a different meeting`() {
        val policy = MeetingPromptPolicy()
        policy.suppress("com.microsoft.teams", 0)
        assertNull(policy.evaluate(MeetingSignal("com.microsoft.teams", true, true), 5_000))
        assertNotNull(policy.evaluate(MeetingSignal("us.zoom.videomeetings", true, true), 5_000))
    }
    @Test fun `calendar can supply a title without inventing which anonymous recording belongs to whom`() {
        val prompt = MeetingPromptPolicy().evaluate(MeetingSignal(null, false, true,
            calendarId = "event-2", calendarTitle = "Acme sync"), 0)
        assertEquals("Acme sync", prompt?.title)
        assertNull(prompt?.packageName)
    }
    @Test fun `generic microphone activity is not sufficient to guess a meeting`() {
        assertNull(MeetingPromptPolicy().evaluate(MeetingSignal(null, true, true), 0))
    }
}
