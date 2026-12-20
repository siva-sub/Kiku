package com.kiku.app.controller

import com.kiku.core.Evidence
import com.kiku.pipeline.gateway.SearchHit
import com.kiku.pipeline.query.Retriever
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MeetingWebTest {
    @Test fun restrictAutomaticQueriesEvenAfterPermission() {
        assertEquals("Apollo 11 landing date", publicSearchTerms("Please search the web for Apollo 11 landing date?"))
        assertEquals("What is the latest Android release", publicSearchTerms("What is the latest Android release?"))
        assertEquals("Android 16 release",publicSearchTerms("Web: Android 16 release"))
        assertEquals("登月日期",publicSearchTerms("搜索一下登月日期？"))
        for (s in listOf("What did we decide?", "Can we ship on Friday?", "Web: token xyzabc",
            "Web: me@example.com", "Web: sk-abcdefg", "Web: https://host/p", "Search the web for our plan",
            "look up project 123456789", "web: one\ntwo", "Web: " + "a".repeat(190))) assertNull(s, publicSearchTerms(s))
    }

    @Test fun localEvidenceStaysFirstClassAndWebIsOptional() = runBlocking {
        val doc=Evidence("guide","Doc","approved",0.85,"c1")
        val base=object:Retriever {
            override suspend fun retrieve(query:String,limit:Int,minScore:Double)=listOf(doc)
        }
        val calls=mutableListOf<String>()
        val extra=WebEvidence(base) { q ->
            calls.add(q);listOf(SearchHit("NASA", "https://nasa.gov/landing", "July 1969"))
        }
        assertEquals(listOf(doc), extra.retrieve("Who owns it?", 4, 0.2))
        assertTrue(calls.isEmpty())
        val results=extra.retrieve("Web: Apollo landing date",2,0.2)
        assertEquals(listOf("Apollo landing date"),calls)
        assertEquals(doc,results.last())
        assertEquals("web-1",results.first().chunkId)
        assertTrue(results.first().sourceFile.contains("nasa.gov"))
        assertTrue(results.first().text.contains("NASA"))
        assertTrue(results.first().text.contains("July 1969"))
        assertEquals(listOf(doc), WebEvidence(base) { emptyList() }.retrieve("Web: Apollo",2,0.2))
    }
}
