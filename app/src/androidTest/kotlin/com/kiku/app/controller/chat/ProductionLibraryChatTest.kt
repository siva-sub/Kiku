package com.kiku.app.controller.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.models.AndroidModelRepository
import com.kiku.core.CleanupStatus
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SlotName
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatScope
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.ml.text.LlamaTextOptions
import com.kiku.pipeline.chat.ChatBudget
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.ChatTurn
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Production-package proof for manual library chat: the installed Qwen lease, an isolated synthetic meeting
 * and the same app grammar adapter the controller uses. No user meeting, microphone, network or fake answer.
 *
 * A missing installed model is an explicit JUnit assumption naming the pack, never a passing test.
 */
@RunWith(AndroidJUnit4::class)
class ProductionLibraryChatTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = AndroidModelRepository(context)

    @After
    fun close() = repository.close()

    @Test
    fun installedQwenAnswersSyntheticLibraryQuestionUnderTheChatGrammar() = runBlocking {
        val lease = installedNotesLease()
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        assertTrue(
            "production APK did not extract libkiku_llm.so into ${nativeDir.absolutePath}",
            File(nativeDir, "libkiku_llm.so").isFile
        )
        val root = File(context.cacheDir, "library-chat-${UUID.randomUUID()}")
        val sessions = SessionStore(File(root, "sessions"))
        seedMeeting(sessions)
        val store = ChatStore(File(root, "chat"), ids = { "production-chat" })
        val slot = ChatGeneratorSlot()
        val engine = GroundedChatEngine(
            conversations = store,
            sessions = sessions,
            notes = NotesStore(sessions),
            generator = slot,
            budget = ChatBudget(maxTokens = 256, deadlineMs = 180_000),
            messageIds = { "production-message-${UUID.randomUUID()}" },
            clock = { System.currentTimeMillis() }
        )
        val conversation = engine.createConversation(ChatScope.AllActive, "Synthetic launch")
        val prepared = engine.prepare(conversation.id, "When is the atlas launch?")
        assertTrue("the synthetic evidence should prepare a turn, was $prepared",
            prepared is ChatTurnResult.Started)
        val turn = (prepared as ChatTurnResult.Started).turn
        assertEquals(setOf("synthetic-meeting"), turn.request.scope.meetingIds.toSet())
        assertTrue("the request must carry the synthetic excerpt",
            turn.request.excerpts.any { it.excerpt.contains("atlas launch") })
        val grammar = LibraryChatGrammar.build(turn.request)
        assertTrue(grammar.contains("\"${turn.request.excerpts.first().citationId}\""))

        val generator = LlamaTextGenerator.open(lease, LlamaTextOptions(nCtx = 2048, maxOutputTokens = 1024))
        try {
            slot.use(GrammarChatGenerator(generator, turn.request))
            val finished = engine.answer(turn)
            assertTrue("the production turn did not reach a terminal state: $finished",
                finished is ChatTurnResult.Finished)
            val message = (finished as ChatTurnResult.Finished).turn.assistantMessage
            assertEquals("a direct fact in the fixture must produce a cited answer",
                ChatMessageStatus.ANSWERED, message.status)
            if (message.status == ChatMessageStatus.ANSWERED) {
                assertTrue("an answered chat turn must carry citations", message.citations.isNotEmpty())
                assertTrue(message.citations.all { cited ->
                    turn.request.excerpts.any { it.citationId == cited.citationId }
                })
                assertTrue("the grammar caps one answer at 200 characters", message.text.length <= 200)
            }
        } finally {
            generator.close()
            root.deleteRecursively()
        }
    }

    private fun seedMeeting(sessions: SessionStore) {
        val utterance = Utterance(
            id = "synthetic-u1",
            sessionId = "synthetic-meeting",
            stream = Stream.ME,
            speaker = SpeakerLabel.You,
            text = "The atlas launch is scheduled for May twelfth.",
            cleanupStatus = CleanupStatus.COMPLETED,
            startMs = 1_000,
            endMs = 4_000
        )
        sessions.writeMeeting(
            SessionMeta("synthetic-meeting", 1_000, 5_000, phase = SessionPhase.DONE),
            "Synthetic launch",
            null,
            listOf(utterance)
        )
        assertTrue(sessions.append(SessionEvent.Heard(utterance)))
    }

    private fun installedNotesLease(): ModelPackLease {
        val pack = repository.defaultPack(SlotName.NOTES)
            ?: throw AssertionError("the catalogue has no default notes pack")
        val row = repository.rows.value.firstOrNull { it.pack.id == pack.id }
        val lease = repository.lease(pack.id)
        if (lease == null) {
            val modelsDir = File(context.filesDir, "models").absolutePath
            assumeTrue(
                "SKIP: ${pack.displayName} (${pack.id}) is not installed: row.state=${row?.state}; " +
                    "expected a complete lease under $modelsDir/blobs",
                false
            )
            error("unreachable: assumeTrue throws on a missing model")
        }
        return lease
    }
}
