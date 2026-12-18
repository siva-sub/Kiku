package com.kiku.pipeline.session

import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId

/** "maybe Ana" is persisted and read back as a maybe, never silently upgraded to a name. */
class SpeakerMaybeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = SessionStore(tmp.newFolder(), ZoneId.of("Asia/Singapore"))

    private fun line(speaker: SpeakerLabel) = Utterance(
        id = "u1",
        sessionId = "s1",
        stream = Stream.THEM,
        speaker = speaker,
        text = "hello",
        startMs = 1_000,
        endMs = 1_500
    )

    @Test
    fun `a maybe speaker stores its person and display`() {
        val maybe = SpeakerLabel.Maybe(SpeakerId("ana"), "Ana")
        val fields = SessionEvent.Heard(line(maybe)).fields()
        assertEquals("maybe:ana", fields["speaker"])
        assertEquals("maybe Ana", fields["speaker_display"])
    }

    @Test
    fun `a maybe is confirmed into a named speaker with the matched person`() {
        val store = store()
        assertTrue(store.append(SessionEvent.Heard(line(SpeakerLabel.Maybe(SpeakerId("ana"), "Ana")))))
        assertTrue(store.append(SessionEvent.Named("s1", 2_000, "maybe:ana", "Ana", "ana")))
        assertEquals(SpeakerLabel.Named(SpeakerId("ana"), "Ana"), store.transcript("s1").single().speaker)
    }

    @Test
    fun `a maybe survives a write and read`() {
        val store = store()
        assertTrue(store.append(SessionEvent.Heard(line(SpeakerLabel.Maybe(SpeakerId("ana"), "Ana")))))
        val projected = store.transcript("s1").single()
        assertEquals(SpeakerLabel.Maybe(SpeakerId("ana"), "Ana"), projected.speaker)
    }
}
