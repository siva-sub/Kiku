package com.kiku.app.controller

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.KikuControllerHost
import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Real application/controller/disk integration; note prose is an explicit fixture, never a fake model result. */
@RunWith(AndroidJUnit4::class)
class ProductionMeetingCrudTest {
    @Test fun correctionsTrashAndRestorePersistWithoutChangingAnotherMeetingOrSavedSpeakers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val controller = requireNotNull(KikuControllerHost.controllerOrNull())
        assertTrue(controller is ProductionAppController)
        val store = SessionStore(context.filesDir)
        val created = mutableListOf<String>()
        val token = UUID.randomUUID().toString().take(8)
        try {
            controller.createMeeting("Device CRUD $token")
            await("creation") { controller.state.value.document?.title == "Device CRUD $token" }
            val id = requireNotNull(controller.state.value.document).id
            created += id
            controller.addMeetingParticipant(id, "Ana")
            await("first participant") { controller.state.value.document?.participants?.size == 1 }
            controller.addMeetingParticipant(id, "Ben")
            await("second participant") { controller.state.value.document?.participants?.size == 2 }
            val people = requireNotNull(controller.state.value.document).participants
            val ana = people.first { it.displayName == "Ana" }
            val ben = people.first { it.displayName == "Ben" }
            val profilesBefore = controller.state.value.profiles.toList()
            controller.addTranscriptTurn(id, "First typed turn", 0, 1000, ana.id)
            await("first turn") { controller.state.value.document?.transcript?.size == 1 }
            controller.addTranscriptTurn(id, "Second typed turn", 1000, 2000, ana.id)
            await("second turn") { controller.state.value.document?.transcript?.size == 2 }
            val first = requireNotNull(controller.state.value.document).transcript.first()
            val second = requireNotNull(controller.state.value.document).transcript.last()
            val revision = MeetingEditor(store).snapshot(id).revision
            NotesStore(store).append(id, NoteVersion("generic", System.currentTimeMillis(), "test-fixture",
                listOf(NoteBullet("Reader-owned fixture note", listOf(Citation(first.id, 0)),
                    BulletKind.FACT, edited = true)), transcriptRevision = revision))
            controller.openSession(id)
            await("fixture notes loaded") { controller.state.value.document?.versions?.size == 1 }
            assertFalse(requireNotNull(controller.state.value.document).notesNeedReview)

            val handwriting = "My exact notes\nKeep punctuation — and spacing."
            controller.saveMyNotes(id, handwriting)
            controller.reassignMeetingSpeaker(id, SpeakerCorrectionScope.Utterances(setOf(first.id)), ben.id)
            await("selected reassignment") { participant(controller, first.id) == ben.id }
            assertEquals(ana.id, participant(controller, second.id))
            assertEquals(handwriting, requireNotNull(controller.state.value.document).myNotes)
            assertTrue(requireNotNull(controller.state.value.document).notesNeedReview)
            controller.undoMeetingEdit(id)
            await("undo reassignment") { participant(controller, first.id) == ana.id }
            assertFalse(requireNotNull(controller.state.value.document).notesNeedReview)
            controller.redoMeetingEdit(id)
            await("redo reassignment") { participant(controller, first.id) == ben.id }
            controller.reassignMeetingSpeaker(id,
                SpeakerCorrectionScope.Speaker(SpeakerLabel.LocalParticipant(ana).storageKey), ben.id)
            await("whole-speaker reassignment") { participant(controller, second.id) == ben.id }
            controller.undoMeetingEdit(id)
            await("undo whole-speaker reassignment") { participant(controller, second.id) == ana.id }
            controller.mergeMeetingParticipants(id, ana.id, ben.id)
            await("atomic participant merge") { controller.state.value.document?.participants?.size == 1 }
            assertEquals(ben.id, participant(controller, second.id))
            controller.undoMeetingEdit(id)
            await("atomic merge undo") { controller.state.value.document?.participants?.size == 2 }
            assertEquals(ana.id, participant(controller, second.id))
            controller.editTranscriptTurn(id, first.id, "Corrected typed turn")
            await("transcript correction") {
                controller.state.value.document?.transcript?.firstOrNull()?.displayText == "Corrected typed turn"
            }
            controller.retimeTranscriptTurn(id, first.id, 1_501, 2_345, "Inline wording")
            await("inline correction reorders the visible transcript") {
                controller.state.value.document?.transcript?.lastOrNull()?.let {
                    it.id == first.id && it.startMs == 1_501L && it.endMs == 2_345L &&
                        it.displayText == "Inline wording"
                } == true
            }
            assertEquals("Inline wording", store.transcript(id).last().displayText)
            assertEquals(ana.id, participant(controller, second.id))
            assertEquals(ben.id, participant(controller, first.id))
            controller.undoMeetingEdit(id)
            await("undo timing and wording together") {
                controller.state.value.document?.transcript?.firstOrNull()?.let {
                    it.id == first.id && it.startMs == first.startMs && it.displayText == "Corrected typed turn"
                } == true
            }
            controller.redoMeetingEdit(id)
            await("redo timing and wording together") {
                controller.state.value.document?.transcript?.lastOrNull()?.let {
                    it.startMs == 1_501L && it.displayText == "Inline wording"
                } == true
            }

            controller.createMeeting("Other device meeting $token")
            await("other meeting") { controller.state.value.document?.title == "Other device meeting $token" }
            val otherId = requireNotNull(controller.state.value.document).id
            created += otherId
            controller.addMeetingParticipant(otherId, "Ben")
            await("other participant") { controller.state.value.document?.participants?.size == 1 }
            val otherPerson = requireNotNull(controller.state.value.document).participants.single()
            controller.addTranscriptTurn(otherId, "Other meeting unchanged", 0, 1000, otherPerson.id)
            await("other turn") { controller.state.value.document?.transcript?.size == 1 }
            controller.openSession(id)
            await("reopen first meeting") { controller.state.value.document?.id == id }
            controller.renameMeetingParticipant(id, ben.id, "Beatrice")
            await("meeting-local rename") {
                controller.state.value.document?.participants?.any { it.displayName == "Beatrice" } == true
            }
            val selected = setOf(first.id, second.id)
            val beforeRemoval = requireNotNull(controller.state.value.document).transcript
            controller.removeTranscriptTurns(id, selected)
            await("remove selected turns together") {
                controller.state.value.document?.hiddenUtteranceIds == selected
            }
            assertTrue(store.transcript(id).isEmpty())
            assertEquals(handwriting, requireNotNull(controller.state.value.document).myNotes)
            controller.undoMeetingEdit(id)
            await("one undo restores the selection") { controller.state.value.document?.transcript == beforeRemoval }
            assertEquals(beforeRemoval, store.transcript(id))
            controller.removeTranscriptTurn(id, first.id)
            await("hidden turn") { controller.state.value.document?.hiddenUtteranceIds?.contains(first.id) == true }
            val beforeTrash = requireNotNull(controller.state.value.document)
            controller.deleteSession(id)
            await("complete trash move") { controller.state.value.trashedMeetings.any { it.sessionId == id } }
            assertTrue(store.fileFor(id) == null)
            controller.restoreTrashedSession(id)
            await("complete restore") { controller.state.value.document?.id == id }
            val restored = requireNotNull(controller.state.value.document)
            assertEquals(handwriting, restored.myNotes)
            assertEquals(beforeTrash.participants, restored.participants)
            assertEquals(beforeTrash.versions, restored.versions)
            assertTrue(restored.hiddenUtteranceIds.contains(first.id))
            assertEquals(first.id, restored.versions.single().bullets.single().citations.single().utteranceId)
            assertTrue(restored.notesNeedReview)
            controller.openSession(otherId)
            await("other meeting still independent") { controller.state.value.document?.id == otherId }
            val other = requireNotNull(controller.state.value.document)
            assertEquals("Ben", other.participants.single().displayName)
            assertEquals("Other meeting unchanged", other.transcript.single().displayText)
            assertTrue(profilesBefore == controller.state.value.profiles)
            controller.deleteSession(id)
            await("second trash move") { controller.state.value.trashedMeetings.any { it.sessionId == id } }
            controller.permanentlyDeleteSession(id)
            await("permanent deletion") { controller.state.value.trashedMeetings.none { it.sessionId == id } }
            assertTrue(store.fileFor(id) == null)
            assertTrue(store.events(id).isEmpty())
        } finally {
            controller.closeSession()
            await("close fixture meeting") { controller.state.value.document == null }
            val trash = SessionTrash(store)
            for (id in created) {
                if (store.fileFor(id) != null) trash.move(id)
                trash.deletePermanently(id)
            }
            controller.refresh()
        }
    }

    private fun participant(controller: AppController, utteranceId: String): String? =
        (controller.state.value.document?.transcript?.firstOrNull { it.id == utteranceId }?.speaker
            as? SpeakerLabel.LocalParticipant)?.participant?.id

    private fun await(step: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(25)
        assertTrue("Timed out at device CRUD step: $step", condition())
    }
}
