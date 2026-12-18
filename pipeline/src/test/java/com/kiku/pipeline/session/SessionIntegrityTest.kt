package com.kiku.pipeline.session

import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.OffsetDateTime
import java.time.ZoneId

class SessionIntegrityTest {
    @get:Rule val tmp = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Singapore")
    private val meta = SessionMeta("s1", 1_761_000_000_000, 1_761_003_600_000)
    private val line = Utterance("stable-1", "s1", Stream.ME, SpeakerLabel.You, "Keep this.",
        startMs = 1_250, endMs = 3_500)

    @Test fun `upstream mandatory date and duration have the specified types`() {
        val parsed = MeetingFile.parse(MeetingFile.render(meta, "Meeting", null, listOf(line), zone))
        assertEquals(meta.startedAtMs, OffsetDateTime.parse(parsed.frontmatter.getValue("date")).toInstant().toEpochMilli())
        assertEquals("60", parsed.frontmatter["duration"])
        assertTrue(parsed.participants.contains("You"))
    }

    @Test fun `rename preserves generated notes unknown sections and precise JSONL identities`() {
        val store = SessionStore(tmp.newFolder(), zone)
        val original = store.writeMeeting(meta, "Old", MeetingNotes("A valuable summary."), listOf(line))
        original.appendText("\n## Custom appendix\n\nKeep reader edits.\n")
        store.append(SessionEvent.Heard(line))
        val renamed = requireNotNull(store.rename("s1", "New title"))
        assertTrue(renamed.readText().contains("A valuable summary."))
        assertTrue(renamed.readText().contains("Keep reader edits."))
        assertEquals(line, (store.events("s1").single() as SessionEvent.Heard).utterance)
    }

    @Test fun `sessions sharing a start minute and title never overwrite each other`() {
        val store = SessionStore(tmp.newFolder(), zone)
        val a = store.writeMeeting(meta, "Same", null, listOf(line))
        val b = store.writeMeeting(meta.copy(id = "s2"), "Same", null, listOf(line.copy(sessionId = "s2")))
        assertNotEquals(a, b)
        assertEquals(2, store.list().size)
        assertNotNull(store.fileFor("s1"))
        assertNotNull(store.fileFor("s2"))
    }

    @Test fun `transcript alone is not advertised as generated notes`() {
        val store = SessionStore(tmp.newFolder(), zone)
        store.writeMeeting(meta, "Meeting", null, listOf(line))
        assertFalse(store.list().single().hasNotes)
    }

    @Test fun `all speakers remain in the participant array rather than silently dropping seventh voice`() {
        val people = (1..14).map { "Name $it" }
        val rendered = MeetingFile.render(meta.copy(participants = people), "T", null, emptyList(), zone)
        assertEquals(people, MeetingFile.parse(rendered).participants)
        assertTrue(rendered.lines().drop(1).indexOf("---") < 20)
    }

    @Test fun `imported inline participant arrays preserve commas quotes and case`() {
        val parsed = MeetingFile.parse("---\nschema: openoats/v1\ntitle: \"T\"\n" +
            "participants: [\"Ana, Jr\", \"BEN\", \"A \\\"B\\\"\"]\n---\n# T\n\n## Transcript\n")
        assertEquals(listOf("Ana, Jr", "BEN", "A \"B\""), parsed.participants)
    }

    @Test fun `unknown enum in one JSONL record does not make the whole session unreadable`() {
        val store = SessionStore(tmp.newFolder(), zone)
        store.append(SessionEvent.Heard(line))
        store.jsonl("s1").appendText("{\"type\":\"phase\",\"session\":\"s1\",\"at\":1,\"phase\":\"FUTURE_STATE\"}\n")
        assertEquals(1, store.events("s1").size)
    }

    @Test fun `session path traversal cannot escape the private sessions directory`() {
        val store = SessionStore(tmp.newFolder(), zone)
        assertThrows(IllegalArgumentException::class.java) { store.jsonl("../outside") }
    }
}
