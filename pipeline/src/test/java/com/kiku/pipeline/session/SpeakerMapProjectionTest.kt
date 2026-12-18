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

/** The per-meeting speaker map must survive on its own, so a re-decode can recompute labels without losing names. */
class SpeakerMapProjectionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = SessionStore(tmp.newFolder(), ZoneId.of("Asia/Singapore"))

    private fun utterance(id: String, speaker: SpeakerLabel) = Utterance(
        id = id,
        sessionId = "s1",
        stream = Stream.THEM,
        speaker = speaker,
        text = "hello",
        startMs = 1_000,
        endMs = 1_500
    )

    @Test
    fun `a named event renames the matching remote label in the projection`() {
        val store = store()
        val remote = utterance("u1", SpeakerLabel.Remote(2))
        assertTrue(store.append(SessionEvent.Heard(remote)))
        assertTrue(
            store.append(
                SessionEvent.Named(
                    sessionId = "s1",
                    atMs = 2_000,
                    label = remote.speaker.storageKey,
                    name = "Ana",
                    personId = "person-1"
                )
            )
        )

        val projected = store.transcript("s1").single()
        assertEquals(SpeakerLabel.Named(SpeakerId("person-1"), "Ana"), projected.speaker)
        // The raw record keeps the label it was written with.
        val raw = store.events("s1").filterIsInstance<SessionEvent.Heard>().single()
        assertEquals(SpeakerLabel.Remote(2), raw.utterance.speaker)
    }

    @Test
    fun `an unknown speaker can be named by the map without touching the audio record`() {
        val store = store()
        val unknown = utterance("u2", SpeakerLabel.Unknown)
        assertTrue(store.append(SessionEvent.Heard(unknown)))
        assertTrue(store.append(SessionEvent.Named("s1", 3_000, unknown.speaker.storageKey, "Ben", "person-2")))
        assertEquals(SpeakerLabel.Named(SpeakerId("person-2"), "Ben"), store.transcript("s1").single().speaker)
    }
}
