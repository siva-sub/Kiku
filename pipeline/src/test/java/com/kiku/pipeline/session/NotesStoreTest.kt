package com.kiku.pipeline.session

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotesStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun setup(): Pair<SessionStore, NotesStore> {
        val store = SessionStore(tmp.newFolder())
        store.writeMeeting(SessionMeta("s1", 1_000, 5_000), "Meeting", null, listOf(
            Utterance("u1", "s1", Stream.ME, SpeakerLabel.You, "Send the report.", startMs = 0, endMs = 2_000)))
        return store to NotesStore(store)
    }
    private fun version(text: String = "Send the report.") = NoteVersion("generic", 10_000, "local:qwen",
        listOf(NoteBullet(text, listOf(Citation("u1", 0)), BulletKind.ACTION)))

    @Test fun `pasted headings cannot split private notes or inject transcript lines`() {
        val (store, notes) = setup()
        val draft = listOf("## Agenda", "## Transcript", "[00:00:03] **You:** draft only",
            "## Summary", "\\## Keep this backslash", "# Heading", "- [ ] Follow up").joinToString("\n")
        notes.saveMyNotes("s1", draft)
        notes.append("s1", version())
        val saved = requireNotNull(store.fileFor("s1")).readText()
        assertEquals(draft, NotesStore(store).read("s1").myNotes)
        assertEquals(listOf("Send the report."), MeetingFile.parse(saved).transcript.map { it.text })
        notes.saveMyNotes("s1", "")
        assertEquals("", notes.read("s1").myNotes)
        assertTrue("draft only" !in requireNotNull(store.fileFor("s1")).readText())
    }

    @Test fun `reader notes and id citations survive reopen and session rename`() {
        val (store, notes) = setup()
        notes.saveMyNotes("s1", "Reader's \"own\" notes\nDo not rewrite.")
        notes.append("s1", version())
        store.rename("s1", "Renamed")
        val read = NotesStore(store).read("s1")
        assertEquals("Reader's \"own\" notes\nDo not rewrite.", read.myNotes)
        assertEquals(version(), read.versions.single())
        assertEquals("u1", read.versions.single().bullets.single().citations.single().utteranceId)
        val content = requireNotNull(store.fileFor("s1")).readText()
        assertTrue(content.contains("x_kiku_note_citations:"))
        assertTrue(content.indexOf("## My notes") < content.indexOf("## Summary"))
    }

    @Test fun `regeneration preserves manually edited bullets and versions can be restored`() {
        val (_, notes) = setup()
        notes.append("s1", version())
        notes.editBullet("s1", 0, "Reader changed this.")
        notes.append("s1", version("Model replacement."))
        val state = notes.read("s1")
        assertEquals(2, state.versions.size)
        assertTrue(state.versions.last().bullets.any { it.text == "Reader changed this." && it.edited })
        notes.restore("s1", 0)
        assertEquals(0, notes.read("s1").selectedVersion)
    }

    @Test fun `editing notes never rewrites or reorders transcript bytes`() {
        val (store, notes) = setup()
        val before = requireNotNull(store.fileFor("s1")).readText().substringAfter("## Transcript")
        notes.saveMyNotes("s1", "A thought.")
        notes.append("s1", version())
        val after = requireNotNull(store.fileFor("s1")).readText().substringAfter("## Transcript")
        assertEquals(before, after)
    }

    @Test fun `transcript revision and action metadata round trip`() {
        val (store, notes) = setup()
        val version = version().copy(
            transcriptRevision = "rev-1",
            actionItems = listOf(ActionItem("Send the report.", "Ana", "2026-11-01"))
        )
        notes.append("s1", version)

        val reopened = NotesStore(store).read("s1").versions.single()
        assertEquals("rev-1", reopened.transcriptRevision)
        assertEquals(listOf(ActionItem("Send the report.", "Ana", "2026-11-01")), reopened.actionItems)
    }

    @Test fun `unknown notes and broken citations remain visible instead of disappearing`() {
        val (_, notes) = setup()
        val missing = version().copy(bullets = listOf(NoteBullet("Still useful.",
            listOf(Citation("deleted-utterance", 12_000)), BulletKind.FACT)))
        notes.append("s1", missing)
        assertEquals(missing, notes.read("s1").versions.single())
    }
}
