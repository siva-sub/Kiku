package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatEngineProvenance
import com.kiku.core.chat.ChatFailure
import com.kiku.core.chat.ChatFailureReason
import com.kiku.core.chat.ChatFailureStage
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** Conversations are local chat history: a crash must leave the earlier turns readable, never a corrupt file. */
class ChatStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun store(root: File = tmp.newFolder()) = ChatStore(root, ids = { "c1" })

    private fun conversation() = ChatScope.Selected(listOf("m1", "m2"))
        .let { scope -> store().create(scope, "scope-rev-1", "Roadmap", atMs = 1_000) }

    private fun user(text: String = "What did we decide?") = ChatMessage(
        id = "msg-user",
        conversationId = "c1",
        role = ChatRole.USER,
        text = text,
        status = ChatMessageStatus.ASKED,
        createdAtMs = 1_100
    )

    private fun assistant(status: ChatMessageStatus = ChatMessageStatus.PENDING) = ChatMessage(
        id = "msg-assistant",
        conversationId = "c1",
        role = ChatRole.ASSISTANT,
        text = "",
        status = status,
        createdAtMs = 1_100
    )

    private fun answered() = ChatMessage(
        id = "msg-assistant",
        conversationId = "c1",
        role = ChatRole.ASSISTANT,
        text = "The launch is in May.",
        status = ChatMessageStatus.ANSWERED,
        createdAtMs = 1_100,
        completedAtMs = 1_400,
        citations = listOf(
            ChatCitation.Transcript(
                citationId = "t:m1:abc",
                meetingId = "m1",
                meetingTitle = "Roadmap",
                excerpt = "We launch in May.",
                sourceHash = "hash-1",
                utteranceId = "u1",
                timestampMs = 12_000,
                speaker = "Ana"
            )
        ),
        engine = ChatEngineProvenance(
            engineId = "grounded-chat-v1",
            providerId = "local:qwen",
            latencyMs = 300,
            scopeRevision = "scope-rev-1",
            corpusRevision = "corpus-rev-1",
            searchedMeetingCount = 2,
            indexedPassageCount = 14,
            searchComplete = true,
            retrievalMode = "lexical-bm25"
        )
    )

    @Test
    fun `a conversation and its answered turn survive a restart`() {
        val root = tmp.newFolder()
        val store = store(root)
        val created = store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        assertEquals("c1", created.id)

        store.appendTurn("c1", user(), assistant())
        assertTrue(store.updateMessage(answered()))

        val reloaded = store(root).load("c1")
        assertNotNull(reloaded)
        assertEquals(ChatScope.AllActive, reloaded?.scope)
        assertEquals("scope-rev-1", reloaded?.scopeRevision)
        assertEquals(2, reloaded?.messages?.size)
        val answer = reloaded?.messages?.last()
        assertEquals(ChatMessageStatus.ANSWERED, answer?.status)
        assertEquals("The launch is in May.", answer?.text)
        assertEquals("local:qwen", answer?.engine?.providerId)
        assertEquals("u1", (answer?.citations?.single() as ChatCitation.Transcript).utteranceId)
        assertEquals(12_000L, (answer?.citations?.single() as ChatCitation.Transcript).timestampMs)
    }

    @Test
    fun `a live pending turn stays pending on normal reads and recovery is explicit`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())

        assertEquals(ChatMessageStatus.PENDING, store(root).load("c1")?.messages?.last()?.status)
        assertEquals(1, store(root).recoverInterrupted().recoveredConversations)
        val recovered = store(root).load("c1")?.messages?.last()
        assertEquals(ChatMessageStatus.INTERRUPTED, recovered?.status)
        assertEquals(ChatFailureReason.INTERRUPTED, recovered?.failure?.reason)
        assertEquals(0, store(root).recoverInterrupted().recoveredConversations)
    }

    @Test
    fun `a crash between an answered record and its citations leaves no uncited answer`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        val answer = answered()
        val inFlight = ChatJournalCodec.transaction(answer).dropLast(1)
        File(root, "c1.jsonl").appendText(inFlight.joinToString("\n", postfix = "\n"))

        val loaded = store(root).load("c1")
        assertEquals(ChatMessageStatus.PENDING, loaded?.messages?.last()?.status)
        assertEquals("", loaded?.messages?.last()?.text)
        assertTrue(loaded?.messages?.none { it.status == ChatMessageStatus.ANSWERED } == true)
    }

    @Test
    fun `a transaction with a mismatched citation count is never committed`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        val lines = ChatJournalCodec.transaction(answered()).toMutableList()
        lines[lines.lastIndex] = lines.last().replace("\"count\":1", "\"count\":2")
        File(root, "c1.jsonl").appendText(lines.joinToString("\n", postfix = "\n"))

        val loaded = store(root).load("c1")
        assertEquals(ChatMessageStatus.PENDING, loaded?.messages?.last()?.status)
        assertTrue(loaded?.messages?.none { it.status == ChatMessageStatus.ANSWERED } == true)
    }

    @Test
    fun `a malformed citation record cannot break earlier turns`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        val lines = ChatJournalCodec.transaction(answered()).toMutableList()
        lines[1] = lines[1].replace("\"timestamp\":12000", "\"timestamp\":-1")
        File(root, "c1.jsonl").appendText(lines.joinToString("\n", postfix = "\n"))

        val loaded = store(root).load("c1")
        assertEquals(2, loaded?.messages?.size)
        assertEquals(ChatMessageStatus.PENDING, loaded?.messages?.last()?.status)
    }

    @Test
    fun `a journal copied under another id is neither loaded nor listed`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        Files.copy(File(root, "c1.jsonl").toPath(), File(root, "c2.jsonl").toPath())

        assertNull(store(root).load("c2"))
        assertEquals(listOf("c1"), store(root).list().map { it.id })
    }

    @Test
    fun `a temporary path symlink cannot receive the first journal write`() {
        val root = tmp.newFolder()
        val outside = tmp.newFile("outside.jsonl").apply { writeText("sentinel") }
        Files.createSymbolicLink(File(root, ".c1.tmp").toPath(), outside.toPath())

        assertEquals("c1", store(root).create(ChatScope.AllActive, "rev", "Roadmap", atMs = 1_000).id)

        assertEquals("sentinel", outside.readText())
        assertNotNull(store(root).load("c1"))
    }

    @Test
    fun `a journal record from another conversation is ignored`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        val foreign = answered().copy(conversationId = "other")
        File(root, "c1.jsonl").appendText(
            ChatJournalCodec.transaction(foreign).joinToString("\n", postfix = "\n")
        )

        val loaded = store(root).load("c1")
        assertEquals(2, loaded?.messages?.size)
        assertEquals(ChatMessageStatus.PENDING, loaded?.messages?.last()?.status)
    }

    @Test
    fun `a bounded journal read reports truncation instead of reading the whole file`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())

        val limited = store(root).load("c1", ChatReadLimit(maxRecords = 1))
        assertTrue(limited?.truncated == true)
        assertEquals(0, limited?.messages?.size)
        assertTrue(store(root).list(ChatReadLimit(maxRecords = 1)).single().truncated)
    }

    @Test
    fun `temporary journal files are never listed`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "rev", "Roadmap", atMs = 1_000)
        File(root, ".c1.tmp").writeText("{}")

        assertEquals(listOf("c1"), store(root).list().map { it.id })
    }

    @Test
    fun `a half-written tail is skipped, not guessed`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "scope-rev-1", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        File(root, "c1.jsonl").appendText("""{"type":"message","conversation":"c1","id":"half""")

        val reloaded = store(root).load("c1")
        assertEquals(2, reloaded?.messages?.size)
        assertEquals("What did we decide?", reloaded?.messages?.first()?.text)
    }

    @Test
    fun `conversation listing is newest first and survives a scope update`() {
        val root = tmp.newFolder()
        var next = 0
        val store = ChatStore(root, ids = { "c${++next}" })
        store.create(ChatScope.AllActive, "rev-a", "Older", atMs = 1_000)
        store.create(ChatScope.Selected(listOf("m1")), "rev-b", "Newer", atMs = 2_000)
        store.setScope("c1", ChatScope.Selected(listOf("m2")), "rev-c", atMs = 1_500)

        val listed = store.list()
        assertEquals(listOf("c2", "c1"), listed.map { it.id })
        assertEquals(ChatScope.Selected(listOf("m2")), store.load("c1")?.scope)
        assertEquals("rev-c", store.load("c1")?.scopeRevision)
    }

    @Test
    fun `a conversation moves to the top when a turn arrives`() {
        val root = tmp.newFolder()
        var next = 0
        val store = ChatStore(root, ids = { "c${++next}" })
        store.create(ChatScope.AllActive, "rev-a", "Older", atMs = 1_000)
        store.create(ChatScope.AllActive, "rev-b", "Newer", atMs = 2_000)
        assertTrue(store.appendTurn("c1", user().copy(createdAtMs = 3_000), assistant().copy(createdAtMs = 3_000)))

        assertEquals(listOf("c1", "c2"), store.list().map { it.id })
    }

    @Test
    fun `delete is explicit and removes only that conversation`() {
        val root = tmp.newFolder()
        var next = 0
        val store = ChatStore(root, ids = { "c${++next}" })
        store.create(ChatScope.AllActive, "rev-a", "One", atMs = 1_000)
        store.create(ChatScope.AllActive, "rev-b", "Two", atMs = 2_000)

        assertTrue(store.delete("c1"))
        assertNull(store.load("c1"))
        assertNotNull(store.load("c2"))
        assertFalse(store.delete("missing"))
    }

    @Test
    fun `a journal symlink pointing outside the store is ignored by the list`() {
        val root = tmp.newFolder()
        val outside = tmp.newFile("outside.jsonl").apply { writeText("{}\n") }
        Files.createSymbolicLink(File(root, "c1.jsonl").toPath(), outside.toPath())

        assertTrue(store(root).list().isEmpty())
    }

    @Test
    fun `an id that escapes the store is rejected before any file is touched`() {
        val root = tmp.newFolder()
        val store = store(root)
        assertThrows(IllegalArgumentException::class.java) {
            store.load("../outside")
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.delete("/tmp/outside")
        }
    }

    @Test
    fun `a failed turn keeps a typed content-free reason and can be updated for retry`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "rev", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        val failed = assistant(ChatMessageStatus.MODEL_UNAVAILABLE).copy(
            completedAtMs = 1_500,
            failure = ChatFailure(ChatFailureReason.MODEL_UNAVAILABLE, ChatFailureStage.GENERATION)
        )
        assertTrue(store.updateMessage(failed))

        val reloaded = store(root).load("c1")?.messages?.last()
        assertEquals(ChatMessageStatus.MODEL_UNAVAILABLE, reloaded?.status)
        assertEquals(ChatFailureReason.MODEL_UNAVAILABLE, reloaded?.failure?.reason)
        assertEquals("", reloaded?.text)
        assertTrue((reloaded?.failure?.reason?.name ?: "").isNotBlank())
    }

    @Test
    fun `a citation round trips without a note timestamp and a transcript with its real timestamp`() {
        val root = tmp.newFolder()
        val store = store(root)
        store.create(ChatScope.AllActive, "rev", "Roadmap", atMs = 1_000)
        store.appendTurn("c1", user(), assistant())
        val note = ChatCitation.ReaderNote(
            citationId = "n:m1:def",
            meetingId = "m1",
            meetingTitle = "Roadmap",
            excerpt = "Ask Ana about the rollout.",
            sourceHash = "hash-note"
        )
        val transcript = (answered().citations.single() as ChatCitation.Transcript)
        store.updateMessage(answered().copy(citations = listOf(transcript, note)))

        val reloaded = store(root).load("c1")?.messages?.last()?.citations.orEmpty()
        assertEquals(2, reloaded.size)
        assertTrue(reloaded[1] is ChatCitation.ReaderNote)
        assertEquals(12_000L, (reloaded[0] as ChatCitation.Transcript).timestampMs)
    }

    @Test
    fun `an unknown conversation is absent rather than fabricated`() {
        assertNull(store().load("missing"))
        assertNull(store().setScope("missing", ChatScope.AllActive, "rev", atMs = 1))
    }

    @Test
    fun `a created conversation has no messages and a stable scope revision`() {
        val store = store()
        val created = store.create(ChatScope.AllActive, "rev", "Roadmap", atMs = 1_000)
        assertEquals(emptyList<ChatMessage>(), created.messages)
        assertEquals(created, store.load("c1"))
    }

    @Test
    fun `a conversation title is bounded to one line`() {
        val store = store()
        val created = store.create(ChatScope.AllActive, "rev", "line one\nline two", atMs = 1_000)
        assertEquals("line one line two", created.title)
        assertEquals(created.title, store.load("c1")?.title)
    }
}
