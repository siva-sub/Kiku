package com.kiku.app.controller.chat

import com.kiku.app.controller.LibraryHit
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.chat.ChatMessage
import com.kiku.core.chat.ChatMessageStatus
import com.kiku.core.chat.ChatRole
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatCorpusBuilder
import com.kiku.pipeline.chat.ChatScopeResolver
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.HybridChatSearch
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SavedChatSearchTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val chat by lazy { ChatStore(tmp.newFolder()) }
    private val sessions by lazy { SessionStore(tmp.newFolder()) }
    private val notes by lazy { NotesStore(sessions) }
    private val search by lazy { SavedChatSearch(chat, sessions, notes, HybridChatSearch()) }

    private class Vectors(val onEmbed: () -> Unit = {}) : TextEmbedder {
        override val modelId = "toy"
        val seen = mutableListOf<String>()
        override suspend fun embed(texts: List<String>): List<FloatArray> {
            onEmbed()
            seen += texts
            return texts.map { floatArrayOf(1f, 0f) }
        }
    }

    private fun seed(): String {
        sessions.writeMeeting(SessionMeta("m1", 10, 20, phase = SessionPhase.DONE), "Plan", null, emptyList())
        notes.saveMyNotes("m1", "Cargo goes by rail.")
        val scope = ChatScopeResolver(sessions).resolve(ChatScope.AllActive)
        val citation = ChatCorpusBuilder(sessions, notes).build(scope).passages.single().citation
        val id = chat.create(ChatScope.AllActive, scope.revision, "Shipments", 1).id
        val question = ChatMessage("q", id, ChatRole.USER, "When is delivery?", ChatMessageStatus.ASKED, 2,
            scopeRevision = scope.revision, scopeEpoch = 0)
        val answer = ChatMessage("a", id, ChatRole.ASSISTANT, "Delivery by rail.", ChatMessageStatus.ANSWERED, 3,
            citations = listOf(citation), scopeRevision = scope.revision, scopeEpoch = 0)
        assertTrue(chat.appendTurn(id, question, answer))
        return id
    }

    @Test
    fun `an archived or deleted conversation cannot be found even by thread id or cached vector`() = runTest {
        val id = seed()
        val warm = Vectors()
        assertEquals(2, search.find("delivery", null, warm, 10).rows.size)
        assertTrue(chat.archive(id))
        val cold = Vectors()
        assertTrue(search.find("delivery", id, cold, 10).rows.isEmpty())
        assertTrue(search.find("delivery", null, warm, 10).rows.isEmpty())
        assertTrue(chat.unarchive(id))
        assertEquals(2, search.find("delivery", id, null, 10).rows.size)
        assertTrue(chat.delete(id))
        assertTrue(search.find("delivery", id, cold, 10).rows.isEmpty())
        assertTrue(cold.seen.isEmpty())
    }

    @Test
    fun `meeting removal keeps the active chat question searchable but never embeds the stale answer`() = runTest {
        val id = seed()
        assertTrue(sessions.archive("m1"))
        val model = Vectors()
        val hits = search.find("delivery", id, model, 10)
        assertFalse((hits.rows.single() as LibraryHit.Saved).answer)
        assertTrue(sessions.unarchive("m1"))
        assertTrue(SessionTrash(sessions).move("m1"))
        assertEquals(1, search.find("delivery", null, model, 10).rows.size)
        assertTrue(model.seen.none { "rail" in it })
    }

    @Test
    fun `a changed note is not embedded through a saved answer in the same scope`() = runTest {
        val id = seed()
        notes.saveMyNotes("m1", "Cargo goes by sea.")
        val model = Vectors()
        assertEquals(1, search.find("delivery", id, model, 10).rows.size)
        assertTrue(model.seen.none { "rail" in it })
    }

    @Test
    fun `scope drift suppresses answers even when the cited meeting remains active`() = runTest {
        val id = seed()
        sessions.writeMeeting(SessionMeta("m2", 30, 40, phase = SessionPhase.DONE), "Next", null, emptyList())
        val model = Vectors()
        assertEquals(1, search.find("delivery", id, model, 10).rows.size)
        assertTrue(model.seen.none { "rail" in it })
    }

    @Test
    fun `a conversation removed during ranking has no surviving hits`() = runTest {
        val id = seed()
        val model = Vectors { chat.delete(id) }
        assertTrue(search.find("delivery", id, model, 10).rows.isEmpty())
    }
}
