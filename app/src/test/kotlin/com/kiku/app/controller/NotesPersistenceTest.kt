package com.kiku.app.controller

import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.DerivedTitle
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SessionMeta
import com.kiku.core.TitleSource
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NotesFailure
import com.kiku.pipeline.notes.NotesFailurePhase
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NoteSectionResult
import com.kiku.pipeline.notes.NotesResult
import com.kiku.pipeline.notes.NotesStats
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.MeetingPatch
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.updateMetadata
import com.kiku.pipeline.suggest.FeedbackPolicy
import com.kiku.core.SuggestionFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NotesPersistenceTest {

    @Test
    fun `a late generation cannot replace reader metadata or access archived action items`() {
        val directory = Files.createTempDirectory("kiku-metadata").toFile()
        try {
            val store = SessionStore(directory)
            val notes = NotesStore(store)
            val id = "session-edit"
            writeMeeting(store, id)
            val automatic = DerivedTitle("Auto title", TitleSource.TOPIC)
            val result = NotesResult(NotesOutcome.TranscriptOnly("offline"), null, emptyList(), "", "",
                NotesStats(0, 0, 0, 0, 0, emptyList()), actionItems = listOf(ActionItem("Review plan")))
            store.updateMetadata(id, "Custom", listOf("Planning"))
            NotesPersistence.write(store, notes, id, result, automatic)
            assertEquals(DerivedTitle("Custom", TitleSource.USER), store.metadata(id)?.title)
            assertEquals(listOf("Planning"), store.list().single().tags)
            assertEquals(result.actionItems, NotesPersistence.readActionItems(store, id))

            assertTrue(store.archive(id))
            val before = requireNotNull(store.fileFor(id)).readText()
            assertTrue(NotesPersistence.readActionItems(store, id).isEmpty())
            NotesPersistence.write(store, notes, id, result.copy(actionItems = listOf(ActionItem("Late"))), automatic)
            assertEquals(before, requireNotNull(store.fileFor(id)).readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `persists action owners and due dates beside the generated bullets`() {
        val directory = Files.createTempDirectory("kiku-notes").toFile()
        try {
            val store = SessionStore(directory)
            val id = "session-notes"
            writeMeeting(store, id)
            val actions = listOf(
                ActionItem("Send the tier comparison", "You", "2026-10-30"),
                ActionItem("Confirm SSO date", "Ana")
            )
            store.updateContent(id) { content ->
                MeetingPatch.metadata(content, mapOf("x_kiku_action_items" to NotesPersistence.actionItemsJson(actions)))
            }
            store.updateContent(id) { content ->
                MeetingPatch.section(content, "Action Items", NotesPersistence.renderActionItems(actions))
            }

            assertEquals(actions, NotesPersistence.readActionItems(store, id))
            val file = store.fileFor(id)!!.readText()
            assertTrue(file.contains("## Action Items"))
            assertTrue(file.contains("[owner:: You] [due:: 2026-10-30]"))
            assertTrue(file.contains("x_kiku_action_items:"))
        } finally {
            directory.deleteRecursively()
        }
    }


    @Test
    fun `writes versions citations my notes action metadata and the derived title together`() {
        val directory = Files.createTempDirectory("kiku-notes-run").toFile()
        try {
            val store = SessionStore(directory)
            val notes = NotesStore(store)
            val id = "session-run"
            writeMeeting(store, id)
            notes.saveMyNotes(id, "ask about SSO")
            val actions = listOf(ActionItem("Send the tier comparison", "You", "2026-10-30"))
            val bullet = NoteBullet(
                text = "Send the tier comparison",
                citations = listOf(Citation("u1", 0)),
                kind = BulletKind.ACTION
            )
            val result = NotesResult(
                outcome = NotesOutcome.Generated("llama.cpp/test"),
                version = NoteVersion("generic", 42, "llama.cpp/test", listOf(bullet)),
                sections = listOf(NoteSectionResult("Action Items", BulletKind.ACTION, listOf(bullet))),
                myNotes = "ask about SSO",
                markdown = "",
                stats = NotesStats(1, 1, 1, 20, 5, emptyList()),
                actionItems = actions
            )

            val warning = NotesPersistence.write(
                store, notes, id, result, DerivedTitle("Acme renewal", TitleSource.TOPIC)
            )

            assertNull(warning)
            val file = store.fileFor(id)!!.readText()
            assertTrue(file.contains("## My notes"))
            assertTrue(file.contains("ask about SSO"))
            assertTrue(file.contains("x_kiku_note_versions:"))
            assertTrue(file.contains("x_kiku_note_citations:"))
            assertTrue(file.contains("x_kiku_notes_stats:"))
            assertTrue(file.contains("[owner:: You] [due:: 2026-10-30]"))
            assertEquals(actions, NotesPersistence.readActionItems(store, id))
            assertEquals("Acme renewal", store.metadata(id)?.title?.text)
            assertEquals(TitleSource.TOPIC, store.metadata(id)?.title?.source)
            notes.editBullet(id, 0, "Send the revised tier comparison")
            assertEquals(actions.map { it.copy(task = "Send the revised tier comparison") },
                NotesPersistence.readActionItems(store, id))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `records stats, attempts and the transcript-only reason`() {
        val result = NotesResult(
            outcome = NotesOutcome.TranscriptOnly("no notes engine produced a valid cited result"),
            version = null,
            sections = emptyList(),
            myNotes = "ask about SSO",
            markdown = "",
            stats = NotesStats(
                totalChunks = 3,
                completedChunks = 1,
                modelCalls = 2,
                tokensGenerated = 144,
                durationMs = 1_200,
                attempts = listOf(
                    com.kiku.pipeline.notes.NotesAttempt(
                        engineId = "local",
                        chunks = 3,
                        success = false,
                        reason = "parse: malformed_output",
                        failure = NotesFailure(NotesFailurePhase.PARSE, "malformed_output")
                    )
                )
            )
        )

        val stats = NotesPersistence.statsJson(result, "model not installed")

        assertTrue(stats.contains("\"chunks\":3"))
        assertTrue(stats.contains("\"tokens\":144"))
        assertTrue(stats.contains("\"engine\":\"local\""))
        assertTrue(stats.contains("\"reason\":\"model not installed\""))
        assertTrue(stats.contains("\"phase\":\"parse\""))
        assertTrue(stats.contains("\"code\":\"malformed_output\""))
    }

    @Test
    fun `feedback metadata records the source and the raised bonus`() {
        val json = NotesPersistence.feedbackJson(
            listOf(
                FeedbackPolicy.Record(
                    suggestionId = "s1",
                    sourceFile = "pricing.md",
                    feedback = SuggestionFeedback.NOT_HELPFUL,
                    bonusAfter = 0.1,
                    atMs = 5
                )
            )
        )

        assertTrue(json.contains("\"source\":\"pricing.md\""))
        assertTrue(json.contains("\"feedback\":\"NOT_HELPFUL\""))
        assertTrue(json.contains("\"bonus\":0.1"))
    }

    private fun writeMeeting(store: SessionStore, id: String) {
        val meta = SessionMeta(
            id = id,
            startedAtMs = 1_700_000_000_000,
            endedAtMs = 1_700_000_060_000,
            phase = SessionPhase.DONE
        )
        store.writeMeeting(
            meta,
            "Standup",
            null,
            listOf(
                Utterance(
                    id = "u1",
                    sessionId = id,
                    stream = Stream.ME,
                    speaker = SpeakerLabel.You,
                    text = "Send the tier comparison by Friday",
                    startMs = 0,
                    endMs = 1_000
                )
            )
        )
    }
}
