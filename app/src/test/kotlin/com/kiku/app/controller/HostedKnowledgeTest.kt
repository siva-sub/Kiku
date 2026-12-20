package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.pipeline.query.Retriever
import com.kiku.pipeline.retrieval.KnowledgeDocument
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HostedKnowledgeTest {
    @Test fun remoteIndexStripsPathsAndNeverEverEmbedsNewDocumentsDuringAMeeting() = runBlocking {
        val cases = mutableListOf<List<String>>()
        val docs = listOf(KnowledgeDocument("sensitive/secret.md", "# Project\nDeadline Thursday"))
        val manual = VoyageVectors(true) { texts ->
            cases += texts
            texts.map { floatArrayOf(0.2f, 0.8f) }
        }
        val built = com.kiku.pipeline.retrieval.KnowledgeBase(manual)
        built.index(docs)
        assertEquals(listOf(listOf("Project\nDeadline Thursday")), cases)
        val live = com.kiku.pipeline.retrieval.KnowledgeBase(VoyageVectors(false) { error("no") }, cachedOnly = true)
        live.restoreCache(built.cacheSnapshot())
        val changed = live.index(listOf(KnowledgeDocument("sensitive/secret.md", "# Project\nChanged!")))
        assertEquals(0, changed.embeddedChunkCount)
        assertEquals(1, live.search("changed").size)
        assertEquals(1, cases.size)
    }

    @Test fun remoteOrderCannotIntroduceEvidenceOrInflateScores() = runBlocking {
        val hits = listOf("first", "second").mapIndexed { i, text ->
            Evidence("secret.md", "", text, 0.8 - i / 10.0, "c$i")
        }
        val local = object : Retriever {
            override suspend fun retrieve(query: String, limit: Int, minScore: Double) = hits
        }
        var last = listOf<String>()
        val remote = OptionalRerank(local) { q, excerpts ->
            assertEquals("latest?", q)
            last = excerpts
            listOf(1, 0)
        }
        assertEquals(hits.reversed(), remote.retrieve("latest?", 2, 0.5))
        assertEquals(listOf("first", "second"), last)
        assertEquals(hits, OptionalRerank(local) { _, _ -> listOf(1, 1) }.retrieve("latest?", 2, 0.5))
        assertEquals(hits, OptionalRerank(local) { _, _ -> null }.retrieve("latest?", 2, 0.5))
    }
}
