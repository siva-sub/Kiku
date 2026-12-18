package com.kiku.app.ui.session

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.ProviderSetting
import com.kiku.app.controller.SessionDocument
import com.kiku.core.ActionItem
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TrashedMeeting
import com.kiku.core.Utterance
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.session.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotesPresentationTest {
    private val line = Utterance("u1", "m", Stream.ME, SpeakerLabel.You, "Agenda", startMs = 0, endMs = 500)
    private val meeting = SessionDocument("m", "Planning", listOf(line), null, myNotes = "My draft")
    private val cloud = AppSnapshot(providers = listOf(ProviderSetting(Role.NOTES, ProviderClass.NETWORK)))

    @Test
    fun offSwitchOrUnavailableTranscriptHidesEveryGenerationEntryPoint() {
        assertNull(cloud.copy(aiEnabled = false, notesProgress = "Working").notesDestination(meeting))
        assertNull(cloud.copy(liveSessionId = "m").notesDestination(meeting))
        assertNull(cloud.notesDestination(meeting.copy(transcript = emptyList())))
        assertNull(cloud.notesDestination(meeting.copy(transcript = listOf(
            line.copy(hiddenByUser = true), line.copy(droppedReason = "echo"), line.copy(text = " ")
        ))))
    }

    @Test
    fun archivedAndTrashedDocumentsCannotRegenerateNotesEvenIfStillOpen() {
        val archived = SessionSummary("m", "Planning", "m.md", 0, emptyList(), 1, false)
        val trashed = TrashedMeeting("m", "Planning", 0, 1, 1)
        assertNull(cloud.copy(archivedMeetings = listOf(archived)).notesDestination(meeting))
        assertNull(cloud.copy(trashedMeetings = listOf(trashed)).notesDestination(meeting))
        val unrelated = cloud.copy(archivedMeetings = listOf(archived.copy(sessionId = "another")))
        assertEquals(NotesDestination.CLOUD, unrelated.notesDestination(meeting))
    }

    @Test
    fun unfinishedMeetingsStayOutsideGenerationUntilFinished() {
        val draft = SessionSummary("m", "Planning", "m.md", 0, emptyList(), 1, false, unfinished = true)
        assertNull(cloud.copy(sessions = listOf(draft)).notesDestination(meeting))
        val finished = cloud.copy(sessions = listOf(draft.copy(unfinished = false)))
        assertEquals(NotesDestination.CLOUD, finished.notesDestination(meeting))
    }

    @Test
    fun generationDisclosesTheConfiguredNotesRouteRatherThanAssumingLocalModels() {
        assertEquals("Cloud", cloud.notesDestination(meeting)?.label)
        val server = ProviderSetting(Role.NOTES, ProviderClass.LOCAL_SERVER)
        assertEquals("Local server", cloud.copy(providers = listOf(server)).notesDestination(meeting)?.label)
        assertEquals("On device", AppSnapshot().notesDestination(meeting)?.label)
    }

    @Test
    fun cloudAndLocalServerDisclosuresExcludePersonalNotes() {
        val remote = requireNotNull(cloud.notesDestination(meeting))
        val server = ProviderSetting(Role.NOTES, ProviderClass.LOCAL_SERVER)
        val selfHosted = requireNotNull(cloud.copy(providers = listOf(server)).notesDestination(meeting))
        val local = requireNotNull(AppSnapshot().notesDestination(meeting))
        assertEquals("Transcript, sound cues and speaker names. My notes aren’t sent.", remote.disclosure)
        assertEquals(remote.disclosure, selfHosted.disclosure)
        assertEquals("On-device summaries can use My notes without changing them.", local.disclosure)
    }

    @Test
    fun deepSeekManualOverrideIdentifiesTheProviderOnlyForTheDirectNotesRoute() {
        val provider = ProviderSetting(Role.NOTES, ProviderClass.NETWORK, "https://api.deepseek.com/v1")
        val direct = cloud.copy(providers = listOf(provider))
        assertEquals("DeepSeek", direct.notesDestination(meeting)?.label)
        assertNull(direct.copy(aiEnabled = false).notesDestination(meeting))
        assertEquals("Cloud", cloud.copy(providers = listOf(
            provider.copy(endpoint = "https://api.deepseek.com.example.org/v1")
        )).notesDestination(meeting)?.label)
    }

    @Test
    fun groupedReadingKeepsEditPositionsAndOnlyShowsMatchingOwnersOnCitedActions() {
        val sources = listOf(Citation("u1", 0), Citation("u2", 600))
        val task = NoteBullet("Send brief", sources, BulletKind.ACTION)
        val fact = task.copy(kind = BulletKind.FACT)
        val other = task.copy(text = "Unassigned")
        val action = ActionItem(task.text, "Ana", "2026-04-10")
        val version = NoteVersion("generic", 0, "test", listOf(task, fact, other),
            actionItems = listOf(action, ActionItem("Unrelated", "Lee")))
        val groups = version.readingSections()
        val actions = groups.getValue(BulletKind.ACTION)
        assertEquals(listOf(0, 2), actions.map { it.index })
        assertEquals(sources, actions.first().bullet.citations)
        assertEquals(listOf(action), actions.first().actions)
        assertEquals(emptyList<ActionItem>(), actions.last().actions)
        assertEquals(emptyList<ActionItem>(), groups.getValue(BulletKind.FACT).single().actions)
    }

    @Test
    fun taskShortcutRetainsTextAndCaretAndTogglesWithoutStackingMarkers() {
        val note = TextFieldValue("Discuss\nBudget", TextRange(11))
        val task = note.toggleNoteMarker("- [ ] ")
        assertEquals("Discuss\n- [ ] Budget", task.text)
        assertEquals(TextRange(17), task.selection)
        assertEquals(note, task.toggleNoteMarker("- [ ] "))
        assertEquals("Discuss\n- Budget", task.toggleNoteMarker("- ").text)
    }
}
