package com.kiku.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kiku.app.controller.ChatMeetingChoice
import com.kiku.app.controller.ChatUiState
import com.kiku.app.controller.LibraryHit
import com.kiku.app.controller.LibraryHits
import com.kiku.app.controller.SearchArea
import com.kiku.app.ui.FixtureWindow
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatConversationSummary
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatManagementUiTest {
    @get:Rule val compose = createComposeRule()
    private val first = ChatConversation("a", "Budget", ChatScope.AllActive, "rev", createdAtMs = 1, updatedAtMs = 2)
    private val second = first.copy(id = "b", title = "Launch")
    private val archived = first.copy(id = "c", title = "Research")
    private val source = ChatCitation.Transcript(
        citationId = "source", meetingId = "notes", meetingTitle = "Review", excerpt = "Plan",
        sourceHash = "hash", utteranceId = "u", timestampMs = 12, speaker = ""
    )
    private val drafts = mutableMapOf<String?, String>()
    private val sent = mutableListOf<String>()
    private val deleted = mutableListOf<String>()
    private val moved = mutableListOf<String>()
    private val restored = mutableListOf<String>()
    private val renamed = mutableListOf<Pair<String, String>>()
    private val retagged = mutableListOf<Pair<String, List<String>>>()
    private var visible by mutableStateOf(true)
    private var state by mutableStateOf(ChatUiState(
        modelName = "Local", current = second, conversations = listOf(summary(first), summary(second)),
        archivedConversations = listOf(summary(archived))
    ))

    private fun summary(chat: ChatConversation) = ChatConversationSummary(
        chat.id, chat.title, chat.scope, chat.scopeRevision, chat.scopeEpoch, chat.createdAtMs, chat.updatedAtMs,
        messageCount = 0, tags = listOf("Planning")
    )

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun draft() = node("chat-question").fetchSemanticsNode().config[SemanticsProperties.InputText].text

    private fun open(chat: ChatConversation) {
        state = state.copy(current = chat, draft = drafts[chat.id].orEmpty())
    }

    private fun show(): StateRestorationTester {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            if (visible) FixtureWindow {
                ChatScreen(
                    state = state,
                    onNewConversation = { open(first.copy(id = "new")) },
                    onOpenConversation = { id -> open(listOf(first, second).single { it.id == id }) },
                    onFind = { query ->
                        val hit = if (query.area == SearchArea.MEETINGS) LibraryHit.Source(source)
                        else LibraryHit.Saved("a", "m", "Budget", "Plan", false, emptyList())
                        LibraryHits(listOf(hit))
                    },
                    onSend = { sent += it },
                    onDraftChange = { id, text ->
                        drafts[id] = text
                        state = state.copy(draft = text)
                    },
                    onArchiveConversation = { moved += it },
                    onUnarchiveConversation = { restored += it },
                    onRenameConversation = { id, title -> renamed += id to title },
                    onSetChatTags = { id, tags -> retagged += id to tags },
                    onDeleteConversation = { deleted += it },
                    onScopeChange = {}, onCancel = {}, onRetry = {}, onCitation = {}, onSeek = { _, _ -> },
                    onDismissError = {}
                )
            }
        }
        return restoration
    }

    @Test fun draftsFollowTheirConversationAcrossSwitchesScreenExitAndRecreation() {
        val restoration = show()
        node("chat-question").performTextReplacement("  Keep this draft  ")
        node("chat-new").performClick()
        assertEquals("", draft())
        node("chat-conversations").performClick()
        node("chat-conversation-open-a").performScrollTo().performClick()
        node("chat-question").performTextReplacement("Other question")
        node("chat-conversations").performClick()
        node("chat-conversation-open-b").performScrollTo().performClick()
        assertEquals("  Keep this draft  ", draft())
        compose.runOnIdle { visible = false }
        node("chat-screen").assertDoesNotExist()
        compose.runOnIdle { visible = true }
        restoration.emulateSavedInstanceStateRestore()
        assertEquals("  Keep this draft  ", draft())
        assertEquals("Other question", drafts["a"])
        assertTrue(sent.isEmpty())
    }

    @Test fun switchingConversationsLocksTheComposerButDoesNotOfferCancelAnswer() {
        state = state.copy(draft = "Pending", switching = true)
        show()
        node("chat-question").assertIsNotEnabled()
        node("chat-send").assertIsNotEnabled()
        node("chat-cancel").assertDoesNotExist()
        assertEquals("Pending", draft())
        compose.runOnIdle { state = state.copy(current = first, draft = "Ready", switching = false) }
        node("chat-question").assertIsEnabled()
        node("chat-send").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("Ready"), sent) }
    }

    @Test fun unassignedDraftIsNotClearedOnSendOrRejectedRequest() {
        state = state.copy(current = null)
        show()
        node("chat-question").performTextReplacement("  First question  ")
        node("chat-send").performClick()
        compose.runOnIdle { state = state.copy(error = "Try again") }
        assertEquals(listOf("First question"), sent)
        assertEquals("  First question  ", drafts[null])
        assertEquals("  First question  ", draft())
        compose.runOnIdle { state = state.copy(current = second, error = null, draft = "") }
        assertEquals("", draft())
    }

    @Test fun searchCanFillAnEmptyDraftButNeverReplaceAnUnsentQuestion() {
        state = state.copy(meetings = listOf(ChatMeetingChoice("notes", "Review")))
        show()
        fun search(text: String) {
            node("chat-find").performClick()
            // The second search can reopen during the composer-to-dialog IME handoff.
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("find-query").fetchSemanticsNodes().size == 1
            }
            node("find-query").performTextReplacement(text)
            node("find-submit").performClick()
            node("find-hit-0").assertExists()
        }
        search("Plan")
        compose.onNodeWithText("Use as a question").performScrollTo().performClick()
        assertEquals("Plan", draft())
        search("Launch")
        compose.onNodeWithText("Use as a question").assertDoesNotExist()
        assertEquals("Plan", drafts["b"])
        assertTrue(sent.isEmpty())
    }

    @Test fun archivedSelectionsCannotBeAppliedOrSilentlyWidened() {
        state = state.copy(scope = ChatScope.Selected(listOf("removed")),
            meetings = listOf(ChatMeetingChoice("notes", "Review")))
        show()
        node("chat-scope-change").performClick()
        node("chat-scope-meeting-removed").assertDoesNotExist()
        node("chat-scope-apply").assertIsNotEnabled()
    }

    @Test fun searchDropsStaleHitsWhenTheLibraryChanges() {
        show()
        node("chat-find").performClick()
        node("find-chats").performClick()
        node("find-query").performTextReplacement("Plan")
        node("find-submit").performClick()
        node("find-hit-0").assertExists()
        compose.runOnIdle { state = state.copy(conversations = listOf(summary(second))) }
        node("find-hit-0").assertDoesNotExist()
    }

    @Test fun unavailableCitationsDoNotOfferNavigationOrPlayback() {
        val answer = ChatMessage("reply", second.id, ChatRole.ASSISTANT, "Answer", ChatMessageStatus.ANSWERED,
            2, citations = listOf(source))
        state = state.copy(current = second.copy(messages = listOf(answer)))
        show()
        node("chat-sources-reply").performClick()
        node("chat-citation-open-source").assertIsNotEnabled()
        node("chat-citation-seek-source").assertDoesNotExist()
    }

    @Test fun historySwipesArchiveAndRestoreTheTargetWithoutOpeningIt() {
        show()
        node("chat-conversations").performClick()
        node("chat-conversation-c").assertDoesNotExist()
        node("chat-conversation-a").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(listOf("a"), moved) }
        node("chat-view-archive").performClick()
        node("chat-conversation-a").assertDoesNotExist()
        node("chat-conversation-open-c").assertDoesNotExist()
        node("chat-conversation-c").performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals(listOf("c"), restored)
            assertEquals(second, state.current)
            assertTrue(deleted.isEmpty())
        }
    }

    @Test fun insideChatSwipesCanCancelDeleteThenArchiveTheOpenChat() {
        show()
        node("chat-history").performTouchInput { swipeLeft() }
        node("chat-delete-cancel").performClick()
        node("chat-history").performTouchInput { swipeRight() }
        compose.runOnIdle {
            assertEquals(listOf("b"), moved)
            assertTrue(deleted.isEmpty())
        }
        node("chat-history").performTouchInput { swipeLeft() }
        node("chat-delete-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf("b"), deleted) }
    }

    @Test fun archivedRowAllowsClearingTagsAndRequiresConfirmationToDelete() {
        show()
        node("chat-conversations").performClick()
        node("chat-view-archive").performClick()
        node("chat-conversation-edit-c").performClick()
        node("chat-tags-input").performTextReplacement("")
        node("chat-metadata-save").performClick()
        compose.runOnIdle {
            assertEquals(listOf("c" to emptyList<String>()), retagged)
            assertTrue(renamed.isEmpty())
        }
        node("chat-conversation-c").performScrollTo().performTouchInput { swipeLeft() }
        node("chat-delete-dialog").assertExists()
        assertTrue(deleted.isEmpty())
        node("chat-delete-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf("c"), deleted) }
    }

    @Test fun editRestoresUnfinishedChangesAndSavesOnlyValidMetadataForTheOpenChat() {
        val restoration = show()
        node("chat-current-edit").performClick()
        node("chat-title-input").assertTextContains("Launch").performTextReplacement("   ")
        node("chat-metadata-save").assertIsNotEnabled()
        node("chat-title-input").performTextReplacement("  Friday launch  ")
        node("chat-tags-input").assertTextContains("Planning").performTextReplacement("#Work, June, work")
        restoration.emulateSavedInstanceStateRestore()
        node("chat-tags-input").assertTextContains("#Work, June, work")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Keep editing").performClick()
        compose.runOnIdle {
            assertTrue(renamed.isEmpty())
            assertTrue(retagged.isEmpty())
        }
        node("chat-metadata-save").performClick()
        compose.runOnIdle {
            assertEquals(listOf("b" to "Friday launch"), renamed)
            assertEquals(listOf("b" to listOf("Work", "June")), retagged)
        }
    }
}
