package com.kiku.app.controller.chat

import com.kiku.app.controller.ChatProgress
import com.kiku.app.controller.ChatUiState
import com.kiku.core.chat.ChatConversation
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.text.GeneratedText
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LibraryChatProgressTest {
    private val pending = ChatMessage("answer", "conv", ChatRole.ASSISTANT, "", ChatMessageStatus.PENDING, 1)
    private val conversation = ChatConversation(
        "conv", "Chat", ChatScope.AllActive, "rev", createdAtMs = 1, updatedAtMs = 1, messages = listOf(pending)
    )
    private val busy = ChatUiState(current = conversation, busy = true, draft = "A follow-up")

    @Test
    fun `split token pieces advance only the status and never expose a draft answer`() = runTest {
        val stages = mutableListOf<ChatProgress>()
        var state = busy
        val raw = "STATUS\tanswered\nANSWER\tPrivate draft\nCITES\te1\nNEAREST\t\n"
        val result = GeneratedText(raw, "fake", 12, 1)
        val decoded = decodeWithProgress({ stage ->
            stages += stage
            state = state.withProgress(pending, stage, isCurrent = true)
            assertEquals(busy.copy(progress = stage), state)
        }) { piece ->
            piece("STATUS\tanswered\nANS")
            assertEquals(ChatProgress.READING, state.progress)
            piece("WER\tP")
            assertEquals(ChatProgress.WRITING, state.progress)
            "rivate draft".forEach { piece(it.toString()) }
            piece("\nCI")
            assertEquals(ChatProgress.CHECKING, state.progress)
            piece("TES\te1\nNEAREST\t\n")
            result
        }
        assertSame(result, decoded)
        assertEquals(listOf(ChatProgress.READING, ChatProgress.WRITING, ChatProgress.CHECKING), stages)
    }

    @Test
    fun `empty answer moves straight to checking rather than inventing writing`() = runTest {
        val stages = mutableListOf<ChatProgress>()
        val raw = "STATUS\tinsufficient\nANSWER\t\nCITES\t\nNEAREST\te1\n"
        decodeWithProgress({ stages += it }) { piece ->
            piece(raw)
            GeneratedText(raw, "fake", 10, 1)
        }
        assertEquals(listOf(ChatProgress.READING, ChatProgress.CHECKING), stages)
    }

    @Test
    fun `native callbacks arriving after cancellation cannot restart progress`() = runTest {
        val stages = mutableListOf<ChatProgress>()
        lateinit var late: (String) -> Unit
        val job = launch {
            decodeWithProgress({ stages += it }) { piece ->
                late = piece
                awaitCancellation()
            }
        }
        yield()
        job.cancelAndJoin()
        late("STATUS\tanswered\nANSWER\tStale\n")
        assertEquals(listOf(ChatProgress.READING), stages)
    }

    @Test
    fun `a stale ticket or a different pending answer cannot change the visible chat`() {
        assertSame(busy, busy.withProgress(pending, ChatProgress.WRITING, isCurrent = false))
        val finished = pending.copy(status = ChatMessageStatus.CANCELLED)
        listOf(
            busy.copy(busy = false), busy.copy(switching = true), busy.copy(current = null),
            busy.copy(current = conversation.copy(id = "other")),
            busy.copy(current = conversation.copy(messages = listOf(pending.copy(id = "retry")))),
            busy.copy(current = conversation.copy(messages = listOf(finished)))
        ).forEach { state ->
            assertSame(state, state.withProgress(pending, ChatProgress.WRITING, isCurrent = true))
        }
    }

    @Test
    fun `refresh preserves only the same pending turn and completion clears progress`() {
        val state = busy.copy(progress = ChatProgress.WRITING)
        assertEquals(state.progress, state.progressFor(conversation.copy(title = "Updated"), busy = true))
        assertNull(state.progressFor(conversation, busy = false))
        assertNull(state.progressFor(conversation.copy(messages = listOf(pending.copy(id = "retry"))), busy = true))
        val done = pending.copy(status = ChatMessageStatus.FAILED)
        assertNull(state.progressFor(conversation.copy(messages = listOf(done)), busy = true))
    }
}
