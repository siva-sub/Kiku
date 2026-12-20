package com.kiku.app.controller.chat

import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatBudget
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.ChatTurn
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app adapter against real journals: the grammar comes from the frozen request, the parser validates its
 * exact ids, and a truncated native decode never becomes an answer.
 */
class LibraryChatAdapterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val messages = AtomicInteger()

    private fun engine(slot: ChatGeneratorSlot, store: ChatStore, sessions: SessionStore): GroundedChatEngine {
        val notes = NotesStore(sessions)
        val utterance = Utterance(
            id = "m1-u1",
            sessionId = "m1",
            stream = Stream.ME,
            speaker = SpeakerLabel.You,
            text = "We launch the atlas program in May.",
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = 1_000,
            endMs = 2_000
        )
        sessions.writeMeeting(SessionMeta("m1", 1_000, 5_000, phase = SessionPhase.DONE),
            "Roadmap", null, listOf(utterance))
        assertTrue(sessions.append(SessionEvent.Heard(utterance)))
        return GroundedChatEngine(
            conversations = store,
            sessions = sessions,
            notes = notes,
            generator = slot,
            budget = ChatBudget(deadlineMs = 2_000),
            messageIds = { "msg-${messages.incrementAndGet()}" },
            clock = { 10_000L }
        )
    }

    private fun store(): ChatStore = ChatStore(tmp.newFolder(), ids = { "conv-1" })

    private fun started(result: ChatTurnResult): ChatTurn {
        assertTrue("expected a started turn, was $result", result is ChatTurnResult.Started)
        return (result as ChatTurnResult.Started).turn
    }

    @Test
    fun `the real adapter adds the frozen grammar and a validated answer is persisted`() = runTest {
        val sessions = SessionStore(tmp.newFolder("sessions"))
        val chat = store()
        val slot = ChatGeneratorSlot()
        val engine = engine(slot, chat, sessions)
        val conversation = engine.createConversation(ChatScope.AllActive, "Roadmap")
        val turn = started(engine.prepare(conversation.id, "atlas program"))
        val fake = FakeGenerator { request ->
            assertTrue("the app adapter must add a grammar", request.grammar.isNotBlank())
            val id = Regex("\"(e[0-9]+)\"").find(request.grammar)?.groupValues?.get(1)
            assertNotNull("the grammar must contain the frozen citation id", id)
            answer("STATUS\tanswered\nANSWER\tIt launches in May.\nCITES\t$id\nNEAREST\t\n")
        }
        slot.use(GrammarChatGenerator(fake, turn.request))

        val result = engine.answer(turn)

        assertTrue(result is ChatTurnResult.Finished)
        val done = (result as ChatTurnResult.Finished).turn.assistantMessage
        assertEquals(ChatMessageStatus.ANSWERED, done.status)
        assertEquals(turn.request.excerpts.first().citationId, done.citations.single().citationId)
        assertTrue(done.text.length <= 200)
        assertTrue(fake.requests.single().grammar.contains("\"e1\""))
    }

    @Test
    fun `on device chat uses only short aliases and resolves them back to the exact journal ids`() = runTest {
        val sessions = SessionStore(tmp.newFolder("local"))
        val slot = ChatGeneratorSlot()
        val engine = engine(slot, store(), sessions)
        val turn = started(engine.prepare(engine.createConversation(ChatScope.AllActive).id, "atlas program"))
        val fake = FakeGenerator { request ->
            assertTrue(request.greedy)
            assertTrue(request.grammar.contains("\"e1\""))
            assertTrue(request.prompt.contains("[e1]"))
            assertFalse(request.prompt.contains(turn.request.excerpts.first().citationId))
            answer("STATUS\tanswered\nANSWER\tIt launches in May.\nCITES\te1\nNEAREST\t\n")
        }
        slot.use(GrammarChatGenerator(fake, turn.request))
        val done = (engine.answer(turn) as ChatTurnResult.Finished).turn.assistantMessage
        assertEquals(ChatMessageStatus.ANSWERED, done.status)
        assertEquals(turn.request.excerpts.first().citationId, done.citations.single().citationId)
    }

    @Test
    fun `a truncated local decode is rejected instead of shown as complete`() = runTest {
        val sessions = SessionStore(tmp.newFolder("sessions"))
        val chat = store()
        val slot = ChatGeneratorSlot()
        val engine = engine(slot, chat, sessions)
        val conversation = engine.createConversation(ChatScope.AllActive, "Roadmap")
        val turn = started(engine.prepare(conversation.id, "atlas program"))
        slot.use(GrammarChatGenerator(FakeGenerator {
            answer("STATUS\tanswered\nANSWER\tPartial answer", complete = false)
        }, turn.request))

        val result = engine.answer(turn)

        assertTrue(result is ChatTurnResult.Finished)
        val done = (result as ChatTurnResult.Finished).turn.assistantMessage
        assertEquals(ChatMessageStatus.FAILED, done.status)
        assertEquals(ChatFailureReason.INVALID_OUTPUT, done.failure?.reason)
        assertTrue(done.text.isEmpty())
    }

    @Test
    fun `no evidence finishes honestly without calling the generator`() = runTest {
        val sessions = SessionStore(tmp.newFolder("sessions"))
        val chat = store()
        val slot = ChatGeneratorSlot()
        val engine = engine(slot, chat, sessions)
        val conversation = engine.createConversation(ChatScope.AllActive, "Roadmap")
        val fake = FakeGenerator { answer("must not be used") }
        slot.use(fake)

        val result = engine.prepare(conversation.id, "quantum zebra submarine")

        assertTrue(result is ChatTurnResult.Finished)
        val done = (result as ChatTurnResult.Finished).turn.assistantMessage
        assertEquals(ChatMessageStatus.INSUFFICIENT, done.status)
        assertEquals(ChatFailureReason.NO_EVIDENCE, done.failure?.reason)
        assertTrue("a fabricated answer was generated without evidence", fake.requests.isEmpty())
        assertFalse(done.text.isNotBlank())
    }

    private fun answer(text: String, complete: Boolean = true) = GeneratedText(
        text = text,
        providerId = "fake",
        tokenCount = 10,
        durationMs = 1,
        complete = complete
    )

    private class FakeGenerator(
        private val respond: (GenerationRequest) -> GeneratedText
    ) : TextGenerator {
        val requests = mutableListOf<GenerationRequest>()
        override val providerId: String = "fake"

        override suspend fun generate(request: GenerationRequest): GeneratedText {
            requests += request
            return respond(request)
        }

        override fun close() = Unit
    }
}
