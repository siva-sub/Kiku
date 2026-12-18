package com.kiku.app.controller.chat

import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatStore
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryChatDraftsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { tmp.newFolder() }
    private val store by lazy { ChatStore(root) }
    private fun create() = store.create(ChatScope.AllActive, "rev", "Draft", 1_000).id

    private fun TestScope.drafts() = LibraryChatDrafts(
        store, backgroundScope, onFailure = {}, dispatcher = StandardTestDispatcher(testScheduler)
    )

    @Test
    fun `switching from a new composer makes the unsent text reachable without sending it`() = runTest {
        val drafts = drafts()
        drafts.save(null, "First")
        drafts.save(null, "Latest")
        assertEquals("Latest", drafts.text(null))
        val id = drafts.beforeSwitch(null, ::create)
        assertEquals(store.list().single().id, id)
        assertEquals("Latest", ChatStore(root).draft(id))
        assertEquals("", drafts.text(null))
        assertTrue(store.list().single().messageCount == 0)
        assertNull(drafts.beforeSwitch(null) { error("empty composer should not create a chat") })
    }

    @Test
    fun `switching and lifecycle flush preserve the latest input per chat`() = runTest {
        val first = create()
        val other = create()
        val drafts = drafts()
        drafts.save(first, "  first  ")
        drafts.beforeSwitch(first) { error("existing chat should not be duplicated") }
        drafts.save(other, "other")
        drafts.flush(other)
        assertEquals("other", ChatStore(root).draft(other))
        drafts.flush()
        assertEquals("  first  ", ChatStore(root).draft(first))
        assertEquals("other", ChatStore(root).draft(other))
        drafts.save(first, "newer")
        drafts.accepted(first, "first")
        assertEquals("newer", drafts.text(first))
        drafts.accepted(first, "newer")
        assertEquals("", drafts.text(first))
        assertEquals("other", drafts.text(other))
    }

    @Test
    fun `a failed transfer keeps the pending prompt instead of overwriting a draft`() = runTest {
        val drafts = drafts()
        val existing = create()
        drafts.save(null, "New words")
        assertTrue(store.saveDraft(existing, "Already here"))
        val failed = runCatching { drafts.beforeSwitch(null) { existing } }
        assertTrue(failed.isFailure)
        assertEquals("New words", ChatStore(root).draft(null))
        assertEquals("Already here", ChatStore(root).draft(existing))
    }

    @Test
    fun `deletion discards pending writes and never revives deleted text`() = runTest {
        val id = create()
        val drafts = drafts()
        drafts.save(id, "pending")
        assertTrue(store.delete(id))
        drafts.discard(id)
        drafts.flush()
        assertEquals("", drafts.text(id))
        assertTrue(store.list().isEmpty())
    }
}
