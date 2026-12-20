package com.kiku.app.ui.chat

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.controller.ChatUiState
import com.kiku.app.controller.LibraryHit
import com.kiku.app.controller.LibraryHits
import com.kiku.app.controller.LibraryQuery
import com.kiku.app.controller.SearchArea
import com.kiku.app.ui.FixtureWindow
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyChatNamesTheModelAndStartsAConversation() {
        val state = ChatUiState(modelName = "Qwen3 4B")
        var newChats = 0
        show(state) { copy(onNew = { newChats++ }) }

        compose.onNodeWithTag("chat-model").assertTextContains("Qwen3 4B", substring = true)
        compose.onNodeWithTag("chat-new").performClick()
        assertEquals(1, newChats)
        compose.onNodeWithTag("chat-send").assertIsNotEnabled()
    }

    @Test
    fun aStarterFillsTheComposerAndNeverSendsByItself() {
        val sent = mutableListOf<String>()
        show(ChatUiState(modelName = "Qwen3.5 · 0.8B",
            meetings = listOf(com.kiku.app.controller.ChatMeetingChoice("m1", "Standup", true)))) {
            copy(onSend = { sent += it })
        }
        photo("welcome")
        compose.onNodeWithTag("chat-prompt-0").performClick()
        compose.onNodeWithTag("chat-question").assertTextContains("What did we decide?")
        assertEquals(emptyList<String>(), sent)
        compose.onNodeWithTag("chat-send").performClick()
        assertEquals(listOf("What did we decide?"), sent)
    }

    @Test
    fun aCompletedAnswerExposesItsSourceOnDemandAndCanBeCopied() {
        val message = ChatMessage("reply", "conv", ChatRole.ASSISTANT,
            "We decided to ship on Friday. Ana will send the release notes to the team.",
            ChatMessageStatus.ANSWERED, 2, citations = listOf(transcriptCitation()))
        show(ChatUiState(current = conversation(userMessage("q1"), message), modelName = "Qwen3.5 · 0.8B",
            meetings = listOf(com.kiku.app.controller.ChatMeetingChoice("m1", "Standup", true)))) { this }
        compose.onNodeWithTag("chat-citation-open-c1").assertDoesNotExist()
        compose.onNodeWithTag("chat-copy-reply").assertExists()
        photo("answer")
        compose.onNodeWithTag("chat-sources-reply").performClick()
        compose.onNodeWithTag("chat-citation-open-c1").assertExists()
        compose.onNodeWithTag("chat-citation-seek-c1").assertExists()
        photo("sources")
    }

    private fun photo(name: String) {
        if (InstrumentationRegistry.getArguments().getString("kiku.visual") != "1") return
        val shot = compose.onNodeWithTag("chat-screen").captureToImage().asAndroidBitmap()
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(dir, "chat-$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun sendTrimsTheQuestionAndClearsTheField() {
        val sent = mutableListOf<String>()
        show(ChatUiState(current = conversation(userMessage("q1")))) { copy(onSend = { sent += it }) }

        compose.onNodeWithTag("chat-question").performTextInput("  What did we decide?  ")
        compose.onNodeWithTag("chat-send").performClick()

        assertEquals(listOf("What did we decide?"), sent)
    }

    @Test
    fun scrollbackDuringANewThreadStaysPutUntilJumpToLatest() {
        val messages = (1..36).map { userMessage("q$it") }
        val thread = conversation(*messages.toTypedArray())
        val state = mutableStateOf(ChatUiState(current = null))
        compose.setContent {
            FixtureWindow {
                ChatScreen(state.value, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {})
            }
        }
        compose.runOnIdle { state.value = ChatUiState(current = thread) }
        compose.onNodeWithTag("chat-message-q36").assertIsDisplayed()
        compose.onNodeWithTag("chat-history").performTouchInput { swipeDown() }
        compose.onNodeWithTag("chat-latest").assertIsDisplayed()
        compose.runOnIdle {
            state.value = state.value.copy(current = thread.copy(messages = messages + userMessage("q37")))
        }
        compose.onNodeWithTag("chat-latest").assertIsDisplayed().performClick()
        compose.onNodeWithTag("chat-message-q37").assertIsDisplayed()
    }

    @Test
    fun pendingProgressChangesInPlaceWithoutExposingPrivateOutput() {
        val pending = assistantMessage("a1", ChatMessageStatus.PENDING, emptyList()).copy(text = "Not checked")
        show(ChatUiState(current = conversation(userMessage("q1"), pending), busy = true,
            progress = com.kiku.app.controller.ChatProgress.WRITING)) { this }
        compose.onNodeWithText("Writing an answer…").assertExists()
        compose.onNodeWithText("Not checked").assertDoesNotExist()
        compose.onNodeWithTag("chat-copy-a1").assertDoesNotExist()
        compose.onNodeWithTag("chat-cancel").assertExists()
    }

    @Test
    fun busyStateOffersCancelInsteadOfSend() {
        var cancels = 0
        show(ChatUiState(current = conversation(), busy = true)) { copy(onCancel = { cancels++ }) }

        compose.onNodeWithTag("chat-send").assertDoesNotExist()
        compose.onNodeWithTag("chat-cancel").performClick()
        assertEquals(1, cancels)
    }

    @Test
    fun failedAnswerOffersRetryAndRealEvidenceActions() {
        val retried = mutableListOf<String>()
        val opened = mutableListOf<ChatCitation>()
        val sought = mutableListOf<Pair<String, Long>>()
        val failed = assistantMessage(
            id = "a1",
            status = ChatMessageStatus.FAILED,
            citations = listOf(transcriptCitation(), readerNoteCitation())
        )
        show(
            ChatUiState(
                current = conversation(userMessage("q1"), failed),
                meetings = listOf(com.kiku.app.controller.ChatMeetingChoice("m1", "Standup", hasAudio = true))
            )
        ) {
            copy(
                onRetry = { retried += it },
                onCitation = { opened += it },
                onSeek = { meetingId, timestampMs -> sought += meetingId to timestampMs }
            )
        }

        compose.onNodeWithText("Transcript evidence · 0:42 · Ana").assertExists()
        compose.onNodeWithText("Reader note · no audio timestamp").assertExists()
        compose.onNodeWithTag("chat-citation-open-c1").performClick()
        assertEquals("c1", opened.single().citationId)
        compose.onNodeWithTag("chat-citation-seek-c1").performClick()
        assertEquals(listOf("m1" to 42_000L), sought)
        compose.onNodeWithTag("chat-retry-a1").performClick()
        assertEquals(listOf("a1"), retried)
    }

    @Test
    fun conversationDeleteRequiresConfirmation() {
        val deleted = mutableListOf<String>()
        val state = ChatUiState(
            current = conversation(),
            conversations = listOf(
                ChatConversation(
                    id = "conv",
                    title = "Standup chat",
                    scope = ChatScope.AllActive,
                    scopeRevision = "rev",
                    createdAtMs = 1,
                    updatedAtMs = 2
                ).let { summary(it) }
            )
        )
        show(state) { copy(onDelete = { deleted += it }) }

        compose.onNodeWithTag("chat-conversations").performClick()
        compose.onNodeWithTag("chat-conversation-delete-conv").performClick()
        compose.onNodeWithTag("chat-delete-dialog").assertExists()
        compose.onNodeWithTag("chat-delete-cancel").performClick()
        assertEquals(emptyList<String>(), deleted)

        compose.onNodeWithTag("chat-conversations").performClick()
        compose.onNodeWithTag("chat-conversation-delete-conv").performClick()
        compose.onNodeWithTag("chat-delete-confirm").performClick()
        assertEquals(listOf("conv"), deleted)
    }

    @Test
    fun searchDoesNotSendAndNeverWidensScopeWhenSwitchingToHistory() {
        val requests = mutableListOf<LibraryQuery>()
        val current = conversation().copy(scope = ChatScope.Selected(listOf("m1")))
        var sent = 0
        show(ChatUiState(current = current, scope = current.scope)) {
            copy(onSend = { sent++ }, onFind = {
                requests.add(it)
                LibraryHits(listOf(LibraryHit.Source(transcriptCitation())), semantic = true)
            })
        }
        compose.onNodeWithTag("chat-find").performClick()
        compose.onNodeWithTag("find-query").performTextInput("deadline")
        compose.onNodeWithTag("find-submit").performClick()
        compose.waitUntil(5_000) { requests.isNotEmpty() }
        compose.onNodeWithTag("find-hit-0").assertExists()
        if (InstrumentationRegistry.getArguments().getString("kiku.visual") == "1") {
            val shot = compose.onNodeWithTag("library-find").captureToImage().asAndroidBitmap()
            val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            File(dir, "geometry-library-search.png").outputStream().use {
                shot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        assertEquals(LibraryQuery("deadline", SearchArea.MEETINGS, current.scope), requests.single())
        compose.onNodeWithTag("find-thread").performClick()
        compose.onNodeWithTag("find-hit-0").assertDoesNotExist()
        compose.onNodeWithTag("find-submit").performClick()
        compose.waitUntil(5_000) { requests.size == 2 }
        assertEquals(current.id, requests.last().conversationId)
        compose.onNodeWithTag("find-chats").performClick()
        compose.onNodeWithTag("find-submit").performClick()
        compose.waitUntil(5_000) { requests.size == 3 }
        assertEquals(SearchArea.CHATS, requests.last().area)
        assertEquals(null, requests.last().conversationId)
        assertEquals(0, sent)
    }

    private fun show(state: ChatUiState, update: ChatCallbacks.() -> ChatCallbacks) {
        val current = mutableStateOf(state)
        val callbacks = ChatCallbacks().update()
        compose.setContent {
            FixtureWindow {
                ChatScreen(
                    state = current.value,
                    onScopeChange = callbacks.onScope,
                    onNewConversation = callbacks.onNew,
                    onOpenConversation = callbacks.onOpen,
                    onSend = callbacks.onSend,
                    onFind = callbacks.onFind,
                    onCancel = callbacks.onCancel,
                    onRetry = callbacks.onRetry,
                    onDeleteConversation = callbacks.onDelete,
                    onCitation = callbacks.onCitation,
                    onSeek = callbacks.onSeek,
                    onDismissError = callbacks.onError
                )
            }
        }
    }

    private data class ChatCallbacks(
        val onScope: (ChatScope) -> Unit = {},
        val onNew: () -> Unit = {},
        val onOpen: (String) -> Unit = {},
        val onSend: (String) -> Unit = {},
        val onFind: suspend (LibraryQuery) -> LibraryHits = { LibraryHits() },
        val onCancel: () -> Unit = {},
        val onRetry: (String) -> Unit = {},
        val onDelete: (String) -> Unit = {},
        val onCitation: (ChatCitation) -> Unit = {},
        val onSeek: (String, Long) -> Unit = { _, _ -> },
        val onError: () -> Unit = {}
    )

    private fun conversation(vararg messages: ChatMessage): ChatConversation = ChatConversation(
        id = "conv",
        title = "Standup chat",
        scope = ChatScope.AllActive,
        scopeRevision = "rev",
        createdAtMs = 1,
        updatedAtMs = 2,
        messages = messages.toList()
    )

    private fun userMessage(id: String): ChatMessage = ChatMessage(
        id = id,
        conversationId = "conv",
        role = ChatRole.USER,
        text = "What did we decide?",
        status = ChatMessageStatus.ASKED,
        createdAtMs = 1
    )

    private fun assistantMessage(
        id: String,
        status: ChatMessageStatus,
        citations: List<ChatCitation>
    ): ChatMessage = ChatMessage(
        id = id,
        conversationId = "conv",
        role = ChatRole.ASSISTANT,
        text = "",
        status = status,
        createdAtMs = 2,
        citations = citations,
        failure = ChatFailure(ChatFailureReason.CITED_SOURCE_CHANGED, ChatFailureStage.VALIDATION)
    )

    private fun transcriptCitation(): ChatCitation.Transcript = ChatCitation.Transcript(
        citationId = "c1",
        meetingId = "m1",
        meetingTitle = "Standup",
        excerpt = "We decided to ship on Friday.",
        sourceHash = "sha256:abc",
        utteranceId = "u1",
        timestampMs = 42_000,
        speaker = "Ana"
    )

    private fun readerNoteCitation(): ChatCitation.ReaderNote = ChatCitation.ReaderNote(
        citationId = "c2",
        meetingId = "m1",
        meetingTitle = "Standup",
        excerpt = "My note to check the deck.",
        sourceHash = "sha256:def"
    )

    private fun summary(conversation: ChatConversation) =
        com.kiku.core.chat.ChatConversationSummary(
            id = conversation.id,
            title = conversation.title,
            scope = conversation.scope,
            scopeRevision = conversation.scopeRevision,
            scopeEpoch = conversation.scopeEpoch,
            createdAtMs = conversation.createdAtMs,
            updatedAtMs = conversation.updatedAtMs,
            messageCount = 0
        )
}
