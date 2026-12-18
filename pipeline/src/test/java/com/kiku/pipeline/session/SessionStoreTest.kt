package com.kiku.pipeline.session

import com.kiku.core.CaptureTier
import com.kiku.core.MeetingNotes
import com.kiku.core.Perspective
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.SuggestionKind
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId

/** The session trail has to survive a process death, so the tests kill it in the middle deliberately. */
class SessionStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zone = ZoneId.of("Asia/Singapore")
    private fun store() = SessionStore(tmp.newFolder(), zone)

    private val meta = SessionMeta(
        id = "s1",
        startedAtMs = 1_761_000_000_000,
        endedAtMs = 1_761_003_600_000,
        captureTier = CaptureTier.PLAYBACK
    )

    private fun utterance(text: String, speaker: SpeakerLabel = SpeakerLabel.You, startMs: Long = 1_000) = Utterance(
        id = "u-$text",
        sessionId = "s1",
        stream = if (speaker == SpeakerLabel.You) Stream.ME else Stream.THEM,
        speaker = speaker,
        text = text,
        cleaned = "$text (cleaned)",
        startMs = startMs,
        endMs = startMs + 500
    )

    @Test
    fun `an event round trips with its speaker, cleanup and text`() {
        val store = store()
        val named = SpeakerLabel.Named(SpeakerId("person-1"), "Ana")
        assertTrue(store.append(SessionEvent.Heard(utterance("hello", named))))

        val events = store.events("s1")
        assertEquals(1, events.size)
        val heard = events.single() as SessionEvent.Heard
        assertEquals("hello", heard.utterance.text)
        assertEquals("hello (cleaned)", heard.utterance.cleaned)
        assertEquals(named, heard.utterance.speaker)
        assertEquals(com.kiku.core.CleanupStatus.PENDING, heard.utterance.cleanupStatus)
    }

    @Test
    fun `local participant and correction fields round trip through jsonl`() {
        val store = store()
        val local = com.kiku.core.MeetingParticipant("participant-1", "s1", "Ana")
        val corrected = utterance("hello", SpeakerLabel.LocalParticipant(local)).copy(
            correctedText = "hello there", hiddenByUser = true, source = com.kiku.core.UtteranceSource.MANUAL
        )
        assertTrue(store.append(SessionEvent.Heard(corrected)))

        val heard = store.events("s1").single() as SessionEvent.Heard
        assertEquals(SpeakerLabel.LocalParticipant(local), heard.utterance.speaker)
        assertEquals("hello there", heard.utterance.correctedText)
        assertEquals("hello there", heard.utterance.displayText)
        assertTrue(heard.utterance.hiddenByUser)
        assertEquals(com.kiku.core.UtteranceSource.MANUAL, heard.utterance.source)
    }

    @Test
    fun `a legacy heard line without correction fields still parses`() {
        val store = store()
        val trail = store.jsonl("s1")
        trail.parentFile.mkdirs()
        trail.writeText("{\"type\":\"heard\",\"session\":\"s1\",\"at\":1500,\"id\":\"u1\"," +
            "\"stream\":\"THEM\",\"speaker\":\"remote_2\",\"speaker_display\":\"Speaker 2\"," +
            "\"text\":\"legacy\",\"cleaned\":null,\"cleanup\":\"COMPLETED\",\"start\":1000,\"end\":1500}\n")

        val heard = store.events("s1").single() as SessionEvent.Heard
        assertEquals(SpeakerLabel.Remote(2), heard.utterance.speaker)
        assertEquals("legacy", heard.utterance.text)
        assertNull(heard.utterance.correctedText)
        assertFalse(heard.utterance.hiddenByUser)
        assertEquals(com.kiku.core.UtteranceSource.ASR, heard.utterance.source)
    }

    @Test
    fun `each event kind keeps its own discriminator`() {
        val store = store()
        store.append(SessionEvent.Heard(utterance("hi")))
        store.append(
            SessionEvent.Gated(
                sessionId = "s1", atMs = 2_000, angle = "pricing", kind = SuggestionKind.PUSHBACK,
                perspective = Perspective.THEIR_CLAIM, shown = false, reason = "novelty 0.2 < 0.35",
                evidenceCount = 2
            )
        )
        store.append(SessionEvent.Named("s1", 3_000, "remote_1", "Ana", "person-1"))
        store.append(SessionEvent.Phase("s1", 4_000, SessionPhase.STOPPING, "flush"))

        val events = store.events("s1")
        assertEquals(4, events.size)
        assertEquals("heard", events[0].type)
        assertEquals("gated", events[1].type)
        assertEquals("named", events[2].type)
        assertEquals("phase", events[3].type)
        // The bug this test exists for: a suggestion's kind and the event's kind used to share a JSON key.
        val gated = events[1] as SessionEvent.Gated
        assertEquals(SuggestionKind.PUSHBACK, gated.kind)
        assertFalse(gated.shown)
        assertEquals("novelty 0.2 < 0.35", gated.reason)
    }

    @Test
    fun `a half-written tail is skipped, not guessed`() {
        val store = store()
        store.append(SessionEvent.Heard(utterance("first")))
        val trail = store.jsonl("s1")
        trail.appendText("""{"session":"s1","at":2000,"id":"u2","str""")

        val events = store.events("s1")
        assertEquals(1, events.size)
        assertEquals("first", (events.single() as SessionEvent.Heard).utterance.text)
    }

    @Test
    fun `the meeting file lands under its own name and lists with its title`() {
        val store = store()
        val file = store.writeMeeting(meta, "Roadmap review", MeetingNotes("sum"), listOf(utterance("hi")))
        assertTrue("was ${file.name}", file.name.startsWith("2025-10-21-0640-roadmap-review"))

        val listed = store.list().single()
        assertEquals("s1", listed.sessionId)
        assertEquals("Roadmap review", listed.title)
        assertEquals(1, listed.utteranceCount)
        assertEquals(meta.startedAtMs, listed.startedAtMs)
        assertEquals(com.kiku.core.UtteranceSource.IMPORTED, store.transcript("s1").single().source)
    }

    @Test
    fun `the list is newest first`() {
        val store = store()
        store.writeMeeting(meta, "Older", null, emptyList())
        store.writeMeeting(meta.copy(id = "s2", startedAtMs = meta.startedAtMs + 86_400_000), "Newer", null, emptyList())
        assertEquals(listOf("Newer", "Older"), store.list().map { it.title })
    }

    @Test
    fun `rename rewrites the title in place and moves the file`() {
        val store = store()
        val before = store.writeMeeting(meta, "Untitled", null, listOf(utterance("hi")))
        val after = store.rename("s1", "Pricing sync")

        assertNotNull(after)
        assertTrue(after!!.name.endsWith("-pricing-sync.md"))
        assertFalse("the old name must not survive", before.exists())
        assertTrue(after.readText().contains("# Pricing sync"))
        assertEquals("USER", MeetingFile.parse(after.readText()).frontmatter["x_kiku_title_source"])
        assertEquals("Pricing sync", store.list().single().title)
        assertEquals(1, store.list().single().utteranceCount)
    }

    @Test
    fun `delete removes the meeting and its trail together`() {
        val store = store()
        val file = store.writeMeeting(meta, "Temp", null, emptyList())
        store.append(SessionEvent.Heard(utterance("hi")))
        val audio = store.audioDirectory("s1")
        assertTrue(audio.mkdirs())
        File(audio, "take.wav").writeBytes(byteArrayOf(1))
        assertTrue(store.delete("s1"))
        assertFalse(file.exists())
        assertFalse(store.jsonl("s1").exists())
        assertFalse(audio.exists())
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun `an unknown session has no events and no file`() {
        val store = store()
        assertEquals(emptyList<SessionEvent>(), store.events("nope"))
        assertNull(store.fileFor("nope"))
        assertFalse(store.delete("nope"))
    }
}
