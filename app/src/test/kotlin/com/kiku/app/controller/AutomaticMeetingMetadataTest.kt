package com.kiku.app.controller

import com.kiku.core.DerivedTitle
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TitleSource
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesOutcome
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.updateMetadata
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomaticMeetingMetadataTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val notes by lazy { NotesStore(store) }
    private val id = "speech"
    private val turn = Utterance("local-turn", id, Stream.ME, SpeakerLabel.You,
        "We approved the travel budget for the Singapore pilot.", startMs = 0, endMs = 800)
    private val fallback = DerivedTitle("Travel budget", TitleSource.TOPIC)
    private val note = """{"section":"Decisions","text":"Travel approved","cites":["u1"]}"""
    private val reply = """{"notes":[$note],"title":"Singapore pilot budget","tags":["Pilot","Travel"]}"""
    private var state = AppSnapshot()
    private var calls = 0

    @Test fun `completed recording can auto-generate once while enabled and idle`() {
        val speech = saveSpeech()
        assertEquals(SessionPhase.DONE, store.metadata(id)?.phase)
        assertFalse(speech.shouldGenerateNotes(state.copy(aiEnabled = false), notes))
        assertFalse(speech.shouldGenerateNotes(state.copy(notesProgress = "Busy"), notes))
        if (speech.shouldGenerateNotes(state, notes)) generate()
        assertEquals(1, calls)
        assertFalse(speech.shouldGenerateNotes(state, notes))
        assertLabels("Singapore pilot budget", listOf("Pilot", "Travel"))
    }

    @Test fun `an import gets local labels immediately and model metadata only on explicit generation`() {
        state = state.copy(importingAudio = true, liveSessionId = id)
        val speech = saveSpeech()
        state = state.copy(importingAudio = false, liveSessionId = null)
        if (speech.shouldGenerateNotes(state, notes)) generate()
        assertEquals(0, calls)
        assertLabels(fallback.text, listOf("Travel budget"))
        generate()
        assertLabels("Singapore pilot budget", listOf("Pilot", "Travel"))
    }

    @Test fun `only visible speech can trigger automatic notes`() {
        assertTrue(store.append(SessionEvent.Heard(turn.copy(hiddenByUser = true))))
        assertTrue(store.append(SessionEvent.Heard(turn.copy(id = "echo", droppedReason = "echo"))))
        val speech = CompletedSpeech(store, SessionMeta(id, 0), state)
        speech.save("asr", null) { null }
        assertFalse(speech.shouldGenerateNotes(state, notes))
        assertLabels("Meeting", emptyList())
    }

    @Test fun `valid model metadata replaces only automatic labels and disappears on transcript correction`() {
        saveSpeech()
        assertLabels(fallback.text, listOf("Travel budget"))
        generate()
        assertLabels("Singapore pilot budget", listOf("Pilot", "Travel"))
        assertTrue(MeetingEditor(store).editTranscript(id, turn.id, "Let us discuss school fees."))
        assertLabels("School fees", listOf("School fees"))
    }

    @Test fun `manual labels including cleared tags win while the provider is answering`() {
        saveSpeech()
        for (tags in listOf(listOf("Pinned"), emptyList())) {
            generate { store.updateMetadata(id, "Reader title", tags) }
            assertLabels("Reader title", tags)
            assertEquals(TitleSource.USER, store.metadata(id)?.title?.source)
        }
        assertEquals(2, notes.read(id).versions.size)
    }

    @Test fun `calendar title stays pinned but tags remain automatic`() {
        saveSpeech(DerivedTitle("Calendar trip", TitleSource.CALENDAR))
        generate()
        assertLabels("Calendar trip", listOf("Pilot", "Travel"))
        assertEquals(TitleSource.CALENDAR, store.metadata(id)?.title?.source)
    }

    @Test fun `partial or invalid optional fields leave cited notes and local fallback intact`() {
        saveSpeech()
        generate("""{"notes":[$note],"title":"Bad\n## Transcript","tags":[false]}""")
        assertLabels(fallback.text, listOf("Travel budget"))
        generate("""{"notes":[$note],"title":"Budget approved","tags":[]}""")
        assertLabels("Budget approved", listOf("Travel budget"))
        generate("""{"notes":[$note],"tags":["Singapore"]}""")
        assertLabels("Budget approved", listOf("Singapore"))
        assertEquals(3, notes.read(id).versions.size)
    }

    @Test fun `a correction during generation cannot revive labels based on removed speech`() {
        saveSpeech()
        generate { assertTrue(MeetingEditor(store).editTranscript(id, turn.id, "School fees")) }
        assertLabels("School fees", listOf("School fees"))
        assertTrue(MeetingEditor(store).notesNeedReview(id))
    }

    @Test fun `an uncited reply cannot roll back a corrected local title or contribute any tags`() {
        saveSpeech()
        generate(reply.replace("u1", "u8")) {
            assertTrue(MeetingEditor(store).editTranscript(id, turn.id, "School fees"))
        }
        assertLabels("School fees", listOf("School fees"))
        assertTrue(notes.read(id).versions.isEmpty())
    }

    @Test fun `disabling AI before or during a request leaves only the local automatic labels`() {
        saveSpeech()
        state = state.copy(aiEnabled = false)
        generate()
        assertEquals(0, calls)
        state = state.copy(aiEnabled = true)
        generate { state = state.copy(aiEnabled = false) }
        assertEquals(1, calls)
        assertTrue(notes.read(id).versions.isEmpty())
        assertLabels(fallback.text, listOf("Travel budget"))
    }

    private fun saveSpeech(title: DerivedTitle? = null): CompletedSpeech {
        val line = if (state.importingAudio) turn.copy(stream = Stream.THEM, speaker = SpeakerLabel.Them) else turn
        assertTrue(store.append(SessionEvent.Heard(line)))
        val meta = SessionMeta(id, 0, phase = SessionPhase.TRANSCRIBING, title = title)
        val speech = CompletedSpeech(store, meta, state)
        speech.save("asr", if (state.importingAudio) "Unrelated calendar" else null) {
            check(!state.importingAudio) { "An import must never use a live session topic" }
            null
        }
        return speech
    }

    private fun generate(response: String = reply, during: () -> Unit = {}) = runBlocking {
        val remote = object : TextGenerator {
            override val providerId = "synthetic"
            override suspend fun generate(request: GenerationRequest): GeneratedText {
                calls++
                during()
                return GeneratedText(response, providerId, 32, 1, complete = true)
            }
            override fun close() = Unit
        }
        val snapshot = MeetingEditor(store).snapshot(id)
        val title = requireNotNull(store.metadata(id)?.title)
        val generator = NotesGenerator(listOf(NotesRung("gateway:network", PromptTypedNotes(remote))))
        val result = generator.generate(snapshot.transcript, NoteTemplates.generic,
            participants = snapshot.participants,
            shouldCancel = { !store.canGenerateNotes(id, state) })
        if (result.outcome != NotesOutcome.Cancelled) {
            NotesPersistence.write(store, notes, id, result, title)
        }
    }

    private fun assertLabels(title: String, tags: List<String>) {
        val reloaded = SessionStore(tmp.root).list().single()
        assertEquals(title, reloaded.title)
        assertEquals(tags, reloaded.tags)
    }
}
