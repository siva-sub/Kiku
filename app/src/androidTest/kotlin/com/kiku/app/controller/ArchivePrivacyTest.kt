package com.kiku.app.controller

import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.app.KikuControllerHost
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatScopeResolver
import com.kiku.pipeline.session.SessionStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Exercise the app’s actual local repositories. Only run in a fresh, isolated preview installation. */
class ArchivePrivacyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val controller get() = checkNotNull(KikuControllerHost.controllerOrNull())
    private val store = SessionStore(context.filesDir)

    private suspend fun until(label: String, match: (AppSnapshot) -> Boolean): AppSnapshot =
        try { withTimeout(15_000) { controller.state.first(match) } } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Timeout waiting for $label", e)
        }

    @Test fun generalSearchDropsArchivedAndTrashedMeetingsWithoutLosingNotes() = runBlocking {
        assumeTrue(context.packageName == "com.kiku.app.offline.speech" && store.list().isEmpty())
        val request = LibraryQuery("indigo", SearchArea.MEETINGS, ChatScope.AllActive)
        controller.createMeeting("Review")
        val id = checkNotNull(until("creation") { it.document?.title == "Review" }.document).id
        controller.addTranscriptTurn(id, "indigo curtains are ready", 0, 1500, null)
        until("turn") { it.document?.transcript?.size == 1 }
        controller.updateSessionMetadata(id, "Supplier call", listOf("#Delivery", "delivery"))
        until("manual metadata") { it.document?.title == "Supplier call" && it.document?.tags == listOf("Delivery") }
        assertTrue(controller.findInLibrary(request).rows.isNotEmpty())
        controller.saveMyNotes(id, "Do not lose this draft.")
        controller.archiveSession(id)
        until("archive") { it.archivedMeetings.any { row -> row.sessionId == id } && it.sessions.isEmpty() }
        assertFalse(store.isActive(id))
        assertTrue(controller.findInLibrary(request).rows.isEmpty())
        assertTrue(ChatScopeResolver(store).resolve(ChatScope.AllActive).meetingIds.isEmpty())
        controller.closeSession()
        until("reader closed") { it.document == null }
        controller.openSession(id)
        until("direct reader access") { it.document?.myNotes == "Do not lose this draft." }
        controller.unarchiveSession(id)
        until("restore") { it.archivedMeetings.isEmpty() && it.sessions.any { row -> row.sessionId == id } }
        assertTrue(controller.findInLibrary(request).rows.isNotEmpty())
        controller.deleteSession(id)
        until("trash") { it.trashedMeetings.any { row -> row.sessionId == id } }
        assertTrue(controller.findInLibrary(request).rows.isEmpty())
        controller.permanentlyDeleteSession(id)
        until("permanent deletion") { it.trashedMeetings.none { row -> row.sessionId == id } }
        assertFalse(store.isActive(id))
    }

    @Test fun unsentDraftIsRetrievableOnlyByItsOwnerAndNeverSearchable() = runBlocking {
        assumeTrue(context.packageName == "com.kiku.app.offline.speech")
        controller.newChat()
        val id = checkNotNull(until("new chat") { it.chat.current != null }.chat.current).id
        controller.saveChatDraft(id, "indigo curtains")
        controller.renameChat(id, "Before the call")
        controller.setChatTags(id, listOf("Delivery"))
        until("edited title and tags") { state -> state.chat.conversations.any {
            it.id == id && it.title == "Before the call" && it.tags == listOf("Delivery")
        } }
        val request = LibraryQuery("indigo", SearchArea.CHATS, ChatScope.AllActive)
        assertTrue(controller.findInLibrary(request).rows.isEmpty())
        controller.archiveChat(id)
        val hidden = until("archive chat") { it.chat.archivedConversations.any { c -> c.id == id } }
        assertTrue(hidden.chat.draft.isBlank() && hidden.chat.conversations.none { it.id == id })
        controller.unarchiveChat(id)
        until("restore chat") { it.chat.conversations.any { c -> c.id == id } }
        controller.openChat(id)
        val chat = until("draft restored") { it.chat.current?.id == id && it.chat.draft == "indigo curtains" }.chat
        assertEquals(0, chat.current?.messages?.size)
        controller.deleteChat(id)
        until("chat deleted") { it.chat.conversations.none { c -> c.id == id } && it.chat.current == null }
        assertTrue(controller.findInLibrary(request).rows.isEmpty())
    }
}
