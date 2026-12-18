package com.kiku.pipeline.chat

import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Retrieval is a real lexical floor over the bounded corpus; below-floor passages are offered as nearest. */
class ChatSearchIndexTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fixture() = ChatFixture(tmp.newFolder())

    private fun corpus(): ChatCorpus {
        val fixture = fixture()
        fixture.meeting(
            "m1", "Roadmap", 1_000,
            listOf(
                fixture.line("m1", "SKU-4417 ships in May.", 1_000),
                fixture.line("m1", "The launch budget is 40 seats.", 2_000)
            ),
            myNotes = "Ana owns the rollout."
        )
        val snapshot = ChatScopeResolver(fixture.sessions).resolve(ChatScope.AllActive)
        return ChatCorpusBuilder(fixture.sessions, fixture.notes).build(snapshot)
    }

    @Test
    fun `a lexical hit returns the passage and its citation`() {
        val search = ChatSearchIndex(corpus()).search("SKU-4417", limit = 5, bm25Floor = 0.01)

        assertEquals(1, search.hits.size)
        assertTrue(search.hits.single().citation.excerpt.contains("SKU-4417"))
        assertFalse(search.hits.single().citation.citationId.isBlank())
    }

    @Test
    fun `a below-floor hit is offered as nearest but not as evidence`() {
        val search = ChatSearchIndex(corpus()).search("launch", limit = 5, bm25Floor = 100.0)

        assertTrue(search.hits.isEmpty())
        assertTrue(search.nearest.any { it.citation.excerpt.contains("launch") })
    }

    @Test
    fun `an empty query returns no evidence and no fabricated nearest passage`() {
        val search = ChatSearchIndex(corpus()).search("   ", limit = 5, bm25Floor = 0.01)

        assertTrue(search.hits.isEmpty())
        assertTrue(search.nearest.isEmpty())
    }

    @Test
    fun `reader notes are retrievable without a timestamp`() {
        val search = ChatSearchIndex(corpus()).search("rollout", limit = 5, bm25Floor = 0.01)

        val citation = search.hits.single().citation
        assertTrue(citation is ChatCitation.ReaderNote)
        assertEquals("m1", citation.meetingId)
    }
}
