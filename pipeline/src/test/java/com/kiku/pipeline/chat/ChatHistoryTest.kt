package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatPreparedCheck
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.text.ScriptedTextGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ChatHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { tmp.newFolder("chat") }
    private var next = 0
    private fun reopen() = ChatStore(root, ids = { "chat${++next}" })
    private val store by lazy { reopen() }

    private fun create() = store.create(ChatScope.AllActive, "revision", "Roadmap", 1_000).id

    private fun question(id: String, message: String = "question") =
        ChatMessage(message, id, ChatRole.USER, "Project rollout roadmap", ChatMessageStatus.ASKED, 2_000)

    @Test
    fun `archive excludes the entire journal from active reads and writes even with bounded replay`() {
        val id = create()
        val other = create()
        val first = question(id)
        assertTrue(store.appendMessage(first))
        assertTrue(store.isActive(id))
        assertTrue(store.archive(id))
        assertTrue(store.archive(id))
        val reloaded = reopen()
        assertFalse(reloaded.isActive(id))
        assertNull(reloaded.load(id, ChatReadLimit(maxRecords = 1)))
        assertEquals(listOf(other), reloaded.list().map { it.id })
        assertEquals(listOf(id), reloaded.listArchived().map { it.id })
        assertFalse(reloaded.appendMessage(question(id, "late")))
        assertFalse(reloaded.updateMessage(first))
        assertNull(reloaded.setScope(id, ChatScope.AllActive, "changed", 3_000))
        assertThrows(IllegalStateException::class.java) {
            ChatStore(root, ids = { id }).create(ChatScope.AllActive, "revision", "Duplicate", 1_000)
        }
        assertTrue(reloaded.unarchive(id))
        assertTrue(reloaded.unarchive(id))
        assertTrue(reopen().isActive(id))
        assertEquals(listOf(first), reopen().load(id)?.messages)
        assertTrue(reopen().listArchived().isEmpty())
    }

    @Test
    fun `manual edits survive later messages and archiving and empty tags override suggestions`() {
        val id = create()
        assertTrue(store.appendMessage(question(id)))
        assertTrue(store.rename(id, "  Release   schedule  "))
        assertTrue(store.setTags(id, listOf("#Team", "team", "May")))
        assertFalse(store.rename(id, " "))
        assertFalse(store.setTags(id, listOf("x".repeat(49))))
        assertTrue(store.appendMessage(question(id, "follow-up")))
        assertEquals("Release schedule", reopen().load(id)?.title)
        assertEquals(listOf("Team", "May"), reopen().list().single().tags)
        assertTrue(store.archive(id))
        assertTrue(store.rename(id, "Kept"))
        assertTrue(store.setTags(id, emptyList()))
        val saved = reopen().listArchived().single()
        assertEquals("Kept", saved.title)
        assertTrue(saved.tags.isEmpty())
        assertTrue(store.unarchive(id))
        assertEquals(saved, reopen().list().single())
    }

    @Test
    fun `drafts survive restart without becoming searchable messages and stay with their archived chat`() {
        val id = create()
        val other = create()
        val text = "  Unfinished\n  question 😀 "
        assertTrue(store.saveDraft(null, "New prompt"))
        assertTrue(store.saveDraft(id, text))
        assertTrue(store.saveDraft(other, "Another"))
        assertEquals(text, reopen().draft(id))
        assertTrue(reopen().load(id)?.messages?.isEmpty() == true)
        assertTrue(store.archive(id))
        assertEquals("", reopen().draft(id))
        assertFalse(store.saveDraft(id, "Late stale write"))
        assertEquals("New prompt", reopen().draft(null))
        assertEquals("Another", reopen().draft(other))
        assertTrue(store.unarchive(id))
        assertEquals(text, reopen().draft(id))
        assertTrue(store.saveDraft(id, ""))
        assertEquals("", reopen().draft(id))
    }

    @Test
    fun `pending draft moves atomically to a new active conversation only`() {
        val id = create()
        assertTrue(store.saveDraft(null, "initial"))
        assertTrue(store.saveDraft(id, "existing"))
        assertFalse(store.attachDraft(id))
        assertTrue(store.saveDraft(id, ""))
        assertTrue(store.archive(id))
        assertFalse(store.attachDraft(id))
        assertTrue(store.unarchive(id))
        assertTrue(store.attachDraft(id))
        assertEquals("initial", reopen().draft(id))
        assertEquals("", reopen().draft(null))
    }

    @Test
    fun `deleting an active or archived chat erases its draft and metadata and blocks late writes`() {
        for (archive in listOf(false, true)) {
            val id = create()
            assertTrue(store.rename(id, "Edited"))
            assertTrue(store.setTags(id, listOf("private")))
            assertTrue(store.saveDraft(id, "Unsent"))
            if (archive) assertTrue(store.archive(id))
            assertTrue(store.delete(id))
            assertFalse(reopen().isActive(id))
            assertFalse(reopen().unarchive(id))
            assertFalse(reopen().saveDraft(id, "Late stale write"))
            assertFalse(reopen().rename(id, "Late title"))
            assertFalse(reopen().setTags(id, listOf("Late")))
            assertTrue(root.walkTopDown().none { it.isFile })
        }
    }

    @Test
    fun `a draft cannot escape the store or alias another journal`() {
        val id = create()
        assertThrows(IllegalArgumentException::class.java) { store.saveDraft("../other", "content") }
        val outside = tmp.newFile("outside").apply { writeText("untouched") }
        Files.createSymbolicLink(File(root, "$id.draft").toPath(), outside.toPath())
        assertFalse(store.saveDraft(id, "edited"))
        assertEquals("untouched", outside.readText())
        assertEquals("", store.draft(id))
    }

    @Test
    fun `archiving blocks prepared turns as well as direct questions and retry by id`() {
        val fixture = ChatFixture(tmp.newFolder("sessions"))
        fixture.meeting("m1", "Release", 1_000, listOf(fixture.line("m1", "We launch in May.", 2_000)))
        val generator = ScriptedTextGenerator("unused") { error("unexpected model call") }
        val engine = GroundedChatEngine(store, fixture.sessions, fixture.notes, generator)
        val id = engine.createConversation(ChatScope.AllActive).id
        assertTrue(store.saveDraft(id, "never included in context"))
        val turn = (engine.prepare(id, "launch") as ChatTurnResult.Started).turn
        assertFalse(turn.request.prompt.contains("never included"))
        assertEquals(ChatPreparedCheck.Ready, engine.validatePrepared(turn))
        assertTrue(store.archive(id))
        val rejected = engine.validatePrepared(turn) as ChatPreparedCheck.Rejected
        assertEquals(ChatFailureReason.CONVERSATION_NOT_FOUND, rejected.failure.reason)
        val send = engine.prepare(id, "launch") as ChatTurnResult.Rejected
        val retry = engine.prepareRetry(id, turn.assistantMessage.id) as ChatTurnResult.Rejected
        assertEquals(ChatFailureReason.CONVERSATION_NOT_FOUND, send.failure.reason)
        assertEquals(ChatFailureReason.CONVERSATION_NOT_FOUND, retry.failure.reason)
        assertTrue(store.unarchive(id))
        val stale = engine.validatePrepared(turn) as ChatPreparedCheck.Rejected
        assertEquals(ChatFailureReason.MESSAGE_NOT_PENDING, stale.failure.reason)
        assertEquals(ChatMessageStatus.INTERRUPTED, store.load(id)?.messages?.last()?.status)
    }
}
