package com.kiku.app.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.kiku.app.controller.AppSnapshot
import com.kiku.app.controller.CompletedSpeech
import com.kiku.app.controller.NotesPersistence
import com.kiku.app.controller.PromptTypedNotes
import com.kiku.app.fake.FakeAppController
import com.kiku.app.ui.sessions.SessionsScreen
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Replay of the visible response from a live provider test with a fictional transcript. No network or key. */
class NotesMetadataReplayTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test fun completedSpeechDisplaysTheGeneratedTitleAndTagsAfterReload() {
        val id = "pilot"
        val store = SessionStore(tmp.root)
        val state = AppSnapshot(aiEnabled = true)
        val notes = NotesStore(store)
        val text = "We approved the Singapore solar pilot for July. Maya will send the cost breakdown by Friday."
        val line = Utterance("line", id, Stream.ME, SpeakerLabel.You, text, startMs = 200, endMs = 6100)
        assertTrue(store.append(SessionEvent.Heard(line)))
        val original = SessionMeta(id, 1797595200000L, phase = SessionPhase.TRANSCRIBING)
        val speech = CompletedSpeech(store, original, state)
        val saved = speech.save("asr", null) { null }
        if (speech.shouldGenerateNotes(state, notes)) {
            val input = MeetingEditor(store).snapshot(id)
            val remote = object : TextGenerator {
                override val providerId = "replay"
                override suspend fun generate(request: GenerationRequest): GeneratedText {
                    check(request.structuredNotes && text in request.prompt)
                    return GeneratedText(reply, providerId, 132, 1)
                }
                override fun close() = Unit
            }
            val generator = NotesGenerator(listOf(NotesRung("gateway:network", PromptTypedNotes(remote))))
            val result = runBlocking { generator.generate(input.transcript, NoteTemplates.generic,
                participants = input.participants) }
            NotesPersistence.write(store, notes, id, result, requireNotNull(saved.title))
        }
        val reloaded = SessionStore(tmp.root)
        val summary = reloaded.list().single()
        assertEquals("Singapore solar pilot approved for July", summary.title)
        assertEquals(listOf("solar pilot", "Singapore", "cost breakdown"), summary.tags)
        assertEquals(3, requireNotNull(NotesStore(reloaded).read(id).current).bullets.size)
        val snapshot = state.copy(sessions = listOf(summary))
        val controller = FakeAppController(snapshot)
        compose.setContent { FixtureWindow { SessionsScreen(controller, snapshot, {}) } }
        compose.onNodeWithText(summary.title).assertIsDisplayed()
        compose.onNodeWithText("#cost breakdown", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("session-row-$id").fixturePhoto("metadata")
    }

    private val reply = """
        {
          "notes": [
            {
              "section": "Summary",
              "text": "The Singapore solar pilot for July was approved. Maya will send the cost breakdown by Friday.",
              "cites": [
                "u1"
              ],
              "owner": null,
              "due": null
            },
            {
              "section": "Action Items",
              "text": "Maya will send the cost breakdown by Friday.",
              "cites": [
                "u1"
              ],
              "owner": null,
              "due": null
            },
            {
              "section": "Decisions",
              "text": "Approved the Singapore solar pilot for July.",
              "cites": [
                "u1"
              ],
              "owner": null,
              "due": null
            }
          ],
          "title": "Singapore solar pilot approved for July",
          "tags": [
            "solar pilot",
            "Singapore",
            "cost breakdown"
          ]
        }
    """.trimIndent()
}
