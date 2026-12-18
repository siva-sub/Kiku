package com.kiku.pipeline.chat

import com.kiku.core.SpeechCue
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.session.SessionEvent
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatPreparedCheck
import com.kiku.core.chat.ChatRole
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionTrash
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.ScriptedTextGenerator
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/** The local grounded chat loop: bounded corpus, frozen request, validated citations and durable outcomes. */
class GroundedChatEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fixture by lazy { ChatFixture(tmp.newFolder("sessions")) }
    private val chatRoot by lazy { tmp.newFolder("chat") }
    private val nextConversation = AtomicInteger()
    private val nextMessage = AtomicInteger()

    private data class Seed(
        val launchId: String = "m1-u1",
        val secretId: String = "m1-u2",
        val rolloutId: String = "m1-u3",
        val priceId: String = "m2-u1"
    )

    private fun seed(): Seed {
        val seed = Seed()
        fixture.meeting(
            "m1", "Roadmap", 1_000,
            listOf(
                fixture.line("m1", "We launch in May.", 12_000, id = seed.launchId),
                fixture.line("m1", "The secret price is 999.", 20_000, id = seed.secretId),
                fixture.line("m1", "Ana owns the rollout.", 40_000, id = seed.rolloutId)
            ),
            myNotes = "Ask Ana about the rollout.\n\nBudget is 40 seats."
        )
        fixture.meeting(
            "m2", "Pricing", 2_000,
            listOf(fixture.line("m2", "Pricing stays local for SKU-4417.", 5_000, id = seed.priceId))
        )
        return seed
    }

    private fun store() = ChatStore(chatRoot, ids = { "conv-${nextConversation.incrementAndGet()}" })

    private fun engine(
        generator: TextGenerator,
        budget: ChatBudget = ChatBudget(deadlineMs = 2_000),
        limits: ChatCorpusLimits = ChatCorpusLimits()
    ) = GroundedChatEngine(
        conversations = store(),
        sessions = fixture.sessions,
        notes = fixture.notes,
        generator = generator,
        budget = budget,
        corpusLimits = limits,
        messageIds = { "msg-${nextMessage.incrementAndGet()}" },
        clock = { 10_000L }
    )

    private fun citationInPrompt(request: GenerationRequest): String =
        Regex("\\[([tn]:[^]]+)]").find(request.prompt)?.groupValues?.get(1).orEmpty()

    private fun answeringGenerator(): ScriptedTextGenerator = ScriptedTextGenerator("fake") { request ->
        val citation = citationInPrompt(request)
        ScriptedTextGenerator.answer(
            "STATUS\tanswered\nANSWER\tThe meeting says so.\nCITES\t$citation"
        )
    }

    private fun started(result: ChatTurnResult): ChatTurn {
        assertTrue("expected started, was $result", result is ChatTurnResult.Started)
        return (result as ChatTurnResult.Started).turn
    }

    private fun finished(result: ChatTurnResult): ChatTurn {
        assertTrue("expected finished, was $result", result is ChatTurnResult.Finished)
        return (result as ChatTurnResult.Finished).turn
    }

    @Test
    fun `a scoped cue is non-spoken context not searchable evidence or quoted text`() {
        val spoken = "The deposit is refundable."
        val cue = SpeechCue("whispering", 1_000, 1_400, "ElevenLabs")
        val line = fixture.line("m1", spoken, 1_000).copy(speechCues = listOf(cue))
        fixture.meeting("m1", "Terms", 100, listOf(line))
        fixture.meeting("m2", "Other", 200, listOf(fixture.line("m2", spoken, 1_000)
            .copy(speechCues = listOf(cue.copy(label = "laughter")))))
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")))
        val turn = started(engine.prepare(conversation.id, "deposit"))
        assertEquals(spoken, turn.request.excerpts.single().excerpt)
        assertTrue(turn.request.prompt.contains("Speech cues (not spoken): whispering"))
        assertFalse(turn.request.prompt.contains("laughter"))
        assertFalse(turn.request.excerpts.single().excerpt.contains("whispering"))
        assertTrue(fixture.sessions.append(SessionEvent.Heard(line.copy(speechCues = emptyList()))))
        assertTrue(engine.validatePrepared(turn) is ChatPreparedCheck.Rejected)
    }

    @Test
    fun `new chat label follows first question but a custom title wins`() {
        seed()
        val engine = engine(answeringGenerator())
        for (title in listOf("New chat", "Custom")) {
            val conversation = engine.createConversation(ChatScope.AllActive, title)
            engine.prepare(conversation.id, "When   do we launch?")
            val expected = if (title == "Custom") title else "When do we launch?"
            assertEquals(expected, store().list().first { it.id == conversation.id }.title)
            engine.prepare(conversation.id, "Q4 budget?")
            assertTrue("Q4 budget" in store().list().first { it.id == conversation.id }.tags)
        }
    }

    @Test
    fun `an answered turn cites real passages across two meetings`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Roadmap questions")
        val turn = started(engine.prepare(conversation.id, "launch pricing SKU-4417"))

        assertEquals(setOf("m1", "m2"), turn.request.scope.meetingIds.toSet())
        assertTrue(turn.request.excerpts.any { it.meetingId == "m1" })
        assertTrue(turn.request.excerpts.any { it.meetingId == "m2" })
        assertFalse(turn.request.search.historyTruncated)
        assertTrue(turn.request.canTransmit)

        val done = finished(engine.answer(turn))
        assertEquals(ChatMessageStatus.ANSWERED, done.assistantMessage.status)
        assertTrue(done.assistantMessage.text.isNotBlank())
        assertTrue(done.assistantMessage.citations.isNotEmpty())
        assertEquals("scripted", done.assistantMessage.engine?.providerId)
        assertEquals(conversation.scopeRevision, done.assistantMessage.engine?.scopeRevision)
        assertTrue((done.assistantMessage.engine?.corpusRevision ?: "").isNotBlank())
        assertEquals(2, done.assistantMessage.engine?.searchedMeetingCount)
    }

    @Test
    fun `a selected scope never reads a meeting outside the selection`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Roadmap only")
        val turn = started(engine.prepare(conversation.id, "launch rollout"))

        assertTrue(turn.request.scope.meetingIds.contains("m1"))
        assertFalse(turn.request.scope.meetingIds.contains("m2"))
        assertTrue(turn.request.prompt.contains("m1"))
        assertFalse(turn.request.prompt.contains("Pricing stays local"))
    }

    @Test
    fun `hidden turns and trash are never evidence`() = runTest {
        val seed = seed()
        val editor = MeetingEditor(fixture.sessions)
        assertTrue(editor.hideUtterance("m1", seed.secretId))
        assertTrue(SessionTrash(fixture.sessions).move("m2"))
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Safe")

        val turn = started(engine.prepare(conversation.id, "launch secret 999"))

        assertTrue(turn.request.prompt.contains("We launch in May."))
        assertFalse(turn.request.prompt.contains("secret price"))
        assertFalse(turn.request.prompt.contains("SKU-4417"))
        assertEquals(listOf("m1"), turn.request.scope.meetingIds)
    }

    @Test
    fun `a transcript correction is reflected in the next frozen request`() = runTest {
        val seed = seed()
        assertTrue(MeetingEditor(fixture.sessions).editTranscript("m1", seed.launchId, "We launch in June."))
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Corrected")

        val turn = started(engine.prepare(conversation.id, "launch"))

        assertTrue(turn.request.prompt.contains("We launch in June."))
        assertFalse(turn.request.prompt.contains("We launch in May."))
    }

    @Test
    fun `a hallucinated citation id rejects the whole answer`() = runTest {
        seed()
        val engine = engine(ScriptedTextGenerator("fake") {
            ScriptedTextGenerator.answer("STATUS\tanswered\nANSWER\tInvented.\nCITES\tt:m9:invented")
        })
        val conversation = engine.createConversation(ChatScope.AllActive, "Hallucination")

        val done = finished(engine.ask(conversation.id, "launch"))

        assertEquals(ChatMessageStatus.FAILED, done.assistantMessage.status)
        assertEquals(ChatFailureReason.INVALID_OUTPUT, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
        assertTrue(done.assistantMessage.citations.isEmpty())
    }

    @Test
    fun `a reader note is cited as a note without an invented timestamp`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Notes")

        val done = finished(engine.ask(conversation.id, "Budget seats"))

        val note = done.assistantMessage.citations.filterIsInstance<ChatCitation.ReaderNote>().firstOrNull()
        assertTrue("a notes question should cite a reader note", note != null)
        assertTrue(done.assistantMessage.citations.none { it is ChatCitation.ReaderNote && it.citationId.isBlank() })
    }

    @Test
    fun `no evidence is insufficient and never calls the model`() = runTest {
        seed()
        val generator = answeringGenerator()
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.AllActive, "Empty")

        val done = finished(engine.ask(conversation.id, "zzzz-unfindable"))

        assertEquals(ChatMessageStatus.INSUFFICIENT, done.assistantMessage.status)
        assertEquals(ChatFailureReason.NO_EVIDENCE, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
        assertTrue(done.request.excerpts.isEmpty())
        assertFalse(done.request.canTransmit)
        assertTrue(generator.requests.isEmpty())
    }

    @Test
    fun `a missing model is unavailable, not an insufficient answer`() = runTest {
        seed()
        val engine = engine(ScriptedTextGenerator("missing") { throw IllegalStateException("no model") })
        val conversation = engine.createConversation(ChatScope.AllActive, "Unavailable")

        val done = finished(engine.ask(conversation.id, "launch"))

        assertEquals(ChatMessageStatus.MODEL_UNAVAILABLE, done.assistantMessage.status)
        assertEquals(ChatFailureReason.MODEL_UNAVAILABLE, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
        assertEquals("missing", done.assistantMessage.engine?.providerId)
    }

    @Test
    fun `cancelling a turn persists a content-free cancelled state`() = runTest {
        seed()
        val gate = CompletableDeferred<Unit>()
        val generator = ScriptedTextGenerator("slow") {
            gate.await()
            ScriptedTextGenerator.answer("STATUS\tanswered\nANSWER\tlate\nCITES\tt:m1:x")
        }
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.AllActive, "Cancel")
        val job = launch { runCatching { engine.ask(conversation.id, "launch") } }
        while (generator.requests.isEmpty()) yield()

        job.cancelAndJoin()

        val message = store().load(conversation.id)?.messages?.last()
        assertEquals(ChatMessageStatus.CANCELLED, message?.status)
        assertEquals(ChatFailureReason.CANCELLED, message?.failure?.reason)
        assertEquals("", message?.text)
    }

    @Test
    fun `a deadline miss is a timed-out turn, not a late answer`() = runTest {
        seed()
        val engine = engine(
            ScriptedTextGenerator("slow") {
                delay(2_000)
                ScriptedTextGenerator.answer("STATUS\tanswered\nANSWER\tlate\nCITES\tt:m1:x")
            },
            budget = ChatBudget(deadlineMs = 20)
        )
        val conversation = engine.createConversation(ChatScope.AllActive, "Timeout")

        val done = finished(engine.ask(conversation.id, "launch"))

        assertEquals(ChatMessageStatus.TIMED_OUT, done.assistantMessage.status)
        assertEquals(ChatFailureReason.TIMED_OUT, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
    }

    @Test
    fun `a retry keeps the failed turn and adds a successful successor`() = runTest {
        seed()
        val calls = AtomicInteger()
        val generator = ScriptedTextGenerator("flaky") { request ->
            if (calls.incrementAndGet() == 1) throw IllegalStateException("first call failed")
            ScriptedTextGenerator.answer(
                "STATUS\tanswered\nANSWER\tRecovered.\nCITES\t${citationInPrompt(request)}"
            )
        }
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.AllActive, "Retry")
        val failed = finished(engine.ask(conversation.id, "launch"))

        val retried = finished(engine.retry(conversation.id, failed.assistantMessage.id))

        assertEquals(ChatMessageStatus.ANSWERED, retried.assistantMessage.status)
        assertEquals(failed.assistantMessage.id, retried.assistantMessage.retryOfMessageId)
        val reloaded = store().load(conversation.id)?.messages.orEmpty()
        assertEquals(ChatMessageStatus.MODEL_UNAVAILABLE, reloaded[1].status)
        assertEquals(ChatMessageStatus.ANSWERED, reloaded[2].status)
    }

    @Test
    fun `prepareRetry freezes the failed turn without calling the generator`() = runTest {
        seed()
        val generator = answeringGenerator()
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.AllActive, "Retry without generating")
        val turn = started(engine.prepare(conversation.id, "launch rollout"))
        val failed = finished(engine.fail(
            turn, ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE, ChatFailureStage.GENERATION)
        ))

        val prepared = engine.prepareRetry(conversation.id, failed.assistantMessage.id)

        assertTrue("expected a prepared retry, was $prepared", prepared is ChatTurnResult.Started)
        val retried = (prepared as ChatTurnResult.Started).turn
        assertEquals("launch rollout", retried.request.question)
        assertEquals(failed.assistantMessage.id, retried.assistantMessage.retryOfMessageId)
        assertTrue("prepareRetry must not generate", generator.requests.isEmpty())

        val missing = engine.prepareRetry(conversation.id, "missing-message")
        assertTrue(missing is ChatTurnResult.Rejected)
        assertEquals(ChatFailureReason.MESSAGE_NOT_FOUND,
            (missing as ChatTurnResult.Rejected).failure.reason)
    }

    @Test
    fun `history from scope B is not sent into a new scope A`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Epoch A")
        val first = finished(engine.ask(conversation.id, "launch"))
        assertEquals(ChatMessageStatus.ANSWERED, first.assistantMessage.status)

        assertTrue(engine.setScope(conversation.id, ChatScope.Selected(listOf("m2")), atMs = 11_000) != null)
        val scopeB = started(engine.prepare(conversation.id, "pricing SKU-4417"))
        assertTrue(scopeB.request.history.isEmpty())

        assertTrue(engine.setScope(conversation.id, ChatScope.Selected(listOf("m1")), atMs = 12_000) != null)
        val scopeAAgain = started(engine.prepare(conversation.id, "launch"))
        assertTrue(scopeAAgain.request.history.isEmpty())
        assertFalse(scopeAAgain.request.prompt.contains("The meeting says so."))
    }

    @Test
    fun `an assistant answer whose source is now hidden is omitted from history`() = runTest {
        val seed = seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Hidden history")
        val first = finished(engine.ask(conversation.id, "launch"))
        assertEquals(ChatMessageStatus.ANSWERED, first.assistantMessage.status)
        assertTrue(MeetingEditor(fixture.sessions).hideUtterance("m1", seed.launchId))

        val turn = started(engine.prepare(conversation.id, "budget"))

        assertFalse(turn.request.history.any { it.role == ChatRole.ASSISTANT })
        assertFalse(turn.request.prompt.contains("The meeting says so."))
    }

    @Test
    fun `prepare is revalidated before egress and refuses a deleted source`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Preflight")
        val turn = started(engine.prepare(conversation.id, "launch"))
        assertTrue(engine.validatePrepared(turn) is ChatPreparedCheck.Ready)

        assertTrue(fixture.sessions.delete("m1"))
        val rejected = engine.validatePrepared(turn)

        assertTrue(rejected is ChatPreparedCheck.Rejected)
        assertEquals(ChatFailureReason.CITED_SOURCE_UNAVAILABLE,
            (rejected as ChatPreparedCheck.Rejected).failure.reason)
    }

    @Test
    fun `prepare is revalidated before egress and refuses a hidden source`() = runTest {
        val seed = seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Preflight hidden")
        val turn = started(engine.prepare(conversation.id, "launch"))
        assertTrue(engine.validatePrepared(turn) is ChatPreparedCheck.Ready)

        assertTrue(MeetingEditor(fixture.sessions).hideUtterance("m1", seed.launchId))
        val rejected = engine.validatePrepared(turn)

        assertTrue(rejected is ChatPreparedCheck.Rejected)
        assertEquals(ChatFailureReason.CITED_SOURCE_HIDDEN,
            (rejected as ChatPreparedCheck.Rejected).failure.reason)
    }

    @Test
    fun `prepare is invalid after the scope epoch changes`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Preflight scope")
        val turn = started(engine.prepare(conversation.id, "launch"))
        assertTrue(engine.setScope(conversation.id, ChatScope.Selected(listOf("m1", "m2")), atMs = 11_000) != null)

        val rejected = engine.validatePrepared(turn)

        assertTrue(rejected is ChatPreparedCheck.Rejected)
        assertEquals(ChatFailureReason.SCOPE_CHANGED, (rejected as ChatPreparedCheck.Rejected).failure.reason)
    }

    @Test
    fun `a completed answer is not pending for egress`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Done")
        val done = finished(engine.ask(conversation.id, "launch"))

        val rejected = engine.validatePrepared(done)

        assertTrue(rejected is ChatPreparedCheck.Rejected)
        assertEquals(ChatFailureReason.MESSAGE_NOT_PENDING, (rejected as ChatPreparedCheck.Rejected).failure.reason)
    }

    @Test
    fun `an explicit scope refresh grants a newly added meeting`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Refresh")
        fixture.meeting("m3", "New meeting", 3_000, listOf(fixture.line("m3", "new evidence", 1_000)))

        assertTrue(engine.ask(conversation.id, "launch") is ChatTurnResult.Rejected)
        val refreshed = requireNotNull(engine.refreshScope(conversation.id))
        assertTrue(refreshed.meetingIds.contains("m3"))
        assertEquals(1L, store().load(conversation.id)?.scopeEpoch)
        val done = finished(engine.ask(conversation.id, "launch"))
        assertEquals(ChatMessageStatus.ANSWERED, done.assistantMessage.status)
    }

    @Test
    fun `a changed all-active scope is rejected until the caller grants the new revision`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Scope")
        val before = conversation.scopeRevision
        fixture.meeting("m3", "New meeting", 3_000, listOf(fixture.line("m3", "new evidence", 1_000)))

        val rejected = engine.ask(conversation.id, "launch")

        assertTrue(rejected is ChatTurnResult.Rejected)
        assertEquals(ChatFailureReason.SCOPE_CHANGED, (rejected as ChatTurnResult.Rejected).failure.reason)
        assertNotEquals(before, rejected.actualScopeRevision)
        assertTrue(store().load(conversation.id)?.messages.orEmpty().isEmpty())

        val renewed = engine.setScope(conversation.id, ChatScope.AllActive, atMs = 11_000)
        assertTrue(renewed != null)
        val done = finished(engine.ask(conversation.id, "launch"))
        assertEquals(ChatMessageStatus.ANSWERED, done.assistantMessage.status)
    }

    @Test
    fun `a pending turn is cancelled when the conversation scope changes`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Pending scope")
        val turn = started(engine.prepare(conversation.id, "launch"))
        assertTrue(engine.setScope(conversation.id, ChatScope.Selected(listOf("m1", "m2")), atMs = 11_000) != null)

        val done = finished(engine.answer(turn))

        assertEquals(ChatMessageStatus.CANCELLED, done.assistantMessage.status)
        assertEquals(ChatFailureReason.SCOPE_CHANGED, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
    }

    @Test
    fun `a source deleted during generation is refused rather than shown as backed`() = runTest {
        val seed = seed()
        val generator = ScriptedTextGenerator("deleting") { request ->
            fixture.sessions.delete("m1")
            ScriptedTextGenerator.answer(
                "STATUS\tanswered\nANSWER\tWe launch in May.\nCITES\t${citationInPrompt(request)}"
            )
        }
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Deleted source")

        val done = finished(engine.ask(conversation.id, "launch"))

        assertEquals(ChatMessageStatus.INSUFFICIENT, done.assistantMessage.status)
        assertEquals(ChatFailureReason.CITED_SOURCE_UNAVAILABLE, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
        assertTrue(done.assistantMessage.citations.none { it.meetingId == "m1" })
        assertFalse(done.assistantMessage.text.contains("May"))
        assertTrue(seed.launchId.isNotBlank())
    }

    @Test
    fun `a source hidden during generation is not exposed`() = runTest {
        val seed = seed()
        val generator = ScriptedTextGenerator("hiding") { request ->
            MeetingEditor(fixture.sessions).hideUtterance("m1", seed.launchId)
            ScriptedTextGenerator.answer(
                "STATUS\tanswered\nANSWER\tWe launch in May.\nCITES\t${citationInPrompt(request)}"
            )
        }
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Hidden source")

        val done = finished(engine.ask(conversation.id, "launch"))

        assertEquals(ChatMessageStatus.INSUFFICIENT, done.assistantMessage.status)
        assertEquals(ChatFailureReason.CITED_SOURCE_HIDDEN, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
    }

    @Test
    fun `a bounded search is disclosed in the frozen request`() = runTest {
        seed()
        val engine = engine(answeringGenerator(), limits = ChatCorpusLimits(maxMeetings = 1))
        val conversation = engine.createConversation(ChatScope.AllActive, "Bounded")

        val turn = started(engine.prepare(conversation.id, "pricing SKU-4417"))

        assertTrue(turn.request.search.coverage.truncated)
        assertFalse(turn.request.search.complete)
        assertTrue(turn.request.prompt.contains("SEARCH: incomplete"))
        assertTrue(turn.request.scope.meetingIds.size == 2)
    }

    @Test
    fun `history and excerpts are bounded and the frozen request names its exact scope`() = runTest {
        seed()
        val engine = engine(
            answeringGenerator(),
            budget = ChatBudget(maxHistoryMessages = 1, maxHistoryChars = 20, maxExcerpts = 2)
        )
        val conversation = engine.createConversation(ChatScope.AllActive, "Bounded prompt")
        val first = finished(engine.ask(conversation.id, "launch"))
        assertEquals(ChatMessageStatus.ANSWERED, first.assistantMessage.status)

        val turn = started(engine.prepare(conversation.id, "pricing SKU-4417"))

        assertTrue(turn.request.history.size <= 1)
        assertTrue(turn.request.history.sumOf { it.text.length } <= 20)
        assertTrue(turn.request.search.historyTruncated)
        assertTrue(turn.request.excerpts.size <= 2)
        assertTrue(turn.request.prompt.length <= ChatBudget().maxPromptChars)
        assertEquals(conversation.scopeRevision, turn.request.scope.revision)
        assertEquals(conversation.scopeRevision, turn.request.scope.revision)
    }

    @Test
    fun `a completed turn stores its engine provenance and survives a reload`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Provenance")
        val done = finished(engine.ask(conversation.id, "launch"))

        val reloaded = store().load(conversation.id)?.messages?.last()
        assertEquals(ChatMessageStatus.ANSWERED, reloaded?.status)
        assertEquals("grounded-chat-v1", reloaded?.engine?.engineId)
        assertEquals("scripted", reloaded?.engine?.providerId)
        assertEquals(2, reloaded?.engine?.searchedMeetingCount)
        assertTrue((reloaded?.engine?.corpusRevision ?: "").isNotBlank())
        assertEquals(reloaded?.citations, done.assistantMessage.citations)
    }

    @Test
    fun `an overlong question is rejected before any message is stored`() = runTest {
        seed()
        val engine = engine(answeringGenerator(), budget = ChatBudget(maxQuestionChars = 10))
        val conversation = engine.createConversation(ChatScope.AllActive, "Long")

        val result = engine.ask(conversation.id, "a question longer than ten characters")

        assertTrue(result is ChatTurnResult.Rejected)
        assertEquals(ChatFailureReason.INVALID_QUESTION, (result as ChatTurnResult.Rejected).failure.reason)
        assertTrue(store().load(conversation.id)?.messages.orEmpty().isEmpty())
    }

    @Test
    fun `a prepared request never carries a whole meeting or library string`() = runTest {
        seed()
        val engine = engine(answeringGenerator(), budget = ChatBudget(maxExcerpts = 1))
        val conversation = engine.createConversation(ChatScope.AllActive, "Bounded egress")

        val turn = started(engine.prepare(conversation.id, "launch pricing"))

        assertEquals(1, turn.request.excerpts.size)
        assertTrue(turn.request.prompt.length < 4_000)
        assertFalse(turn.request.prompt.contains("The secret price is 999."))
        assertEquals(conversation.scopeRevision, turn.request.scope.revision)
    }

    @Test
    fun `explicit cancellation of a prepared turn is persisted`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Cancel prepared")
        val turn = started(engine.prepare(conversation.id, "launch"))

        val cancelled = finished(engine.cancel(turn))

        assertEquals(ChatMessageStatus.CANCELLED, cancelled.assistantMessage.status)
        assertEquals(ChatFailureReason.CANCELLED, cancelled.assistantMessage.failure?.reason)
        assertEquals(ChatMessageStatus.CANCELLED, store().load(conversation.id)?.messages?.last()?.status)
    }

    @Test
    fun `a parent transport can complete the exact frozen request without a local model call`() = runTest {
        seed()
        val generator = answeringGenerator()
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Cloud")
        val turn = started(engine.prepare(conversation.id, "launch"))
        val citation = turn.request.excerpts.first().citationId

        val done = finished(
            engine.complete(
                turn,
                "STATUS\tanswered\nANSWER\tThe cloud answered.\nCITES\t$citation",
                "gateway:openai",
                42
            )
        )

        assertEquals(ChatMessageStatus.ANSWERED, done.assistantMessage.status)
        assertEquals("The cloud answered.", done.assistantMessage.text)
        assertEquals("gateway:openai", done.assistantMessage.engine?.providerId)
        assertEquals(42L, done.assistantMessage.engine?.latencyMs)
        assertEquals(conversation.scopeRevision, turn.request.scope.revision)
        assertTrue(generator.requests.isEmpty())
    }

    @Test
    fun `a parent transport answer with an invented citation is rejected`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Cloud reject")
        val turn = started(engine.prepare(conversation.id, "launch"))

        val done = finished(
            engine.complete(turn, "STATUS\tanswered\nANSWER\tInvented.\nCITES\tt:m9:x", "gateway", 1)
        )

        assertEquals(ChatMessageStatus.FAILED, done.assistantMessage.status)
        assertEquals(ChatFailureReason.INVALID_OUTPUT, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
    }

    @Test
    fun `a source corrected during generation is refused as changed`() = runTest {
        val seed = seed()
        val generator = ScriptedTextGenerator("editing") { request ->
            MeetingEditor(fixture.sessions).editTranscript("m1", seed.launchId, "We launch in June.")
            ScriptedTextGenerator.answer(
                "STATUS\tanswered\nANSWER\tWe launch in May.\nCITES\t${citationInPrompt(request)}"
            )
        }
        val engine = engine(generator)
        val conversation = engine.createConversation(ChatScope.Selected(listOf("m1")), "Changed source")

        val done = finished(engine.ask(conversation.id, "launch"))

        assertEquals(ChatMessageStatus.INSUFFICIENT, done.assistantMessage.status)
        assertEquals(ChatFailureReason.CITED_SOURCE_CHANGED, done.assistantMessage.failure?.reason)
        assertEquals("", done.assistantMessage.text)
    }

    @Test
    fun `citation resolution is available for saved answers`() = runTest {
        seed()
        val engine = engine(answeringGenerator())
        val conversation = engine.createConversation(ChatScope.AllActive, "Resolve")
        val done = finished(engine.ask(conversation.id, "launch"))

        val resolved = ChatCitationResolver(fixture.sessions, fixture.notes).resolve(done.assistantMessage.citations)

        assertTrue(resolved.isNotEmpty())
        assertTrue(resolved.all { it.status == ChatCitationStatus.AVAILABLE })
    }
}
