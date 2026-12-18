package com.kiku.app.ui.sessions

import com.kiku.pipeline.session.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionFiltersTest {

    private fun session(id: String, title: String, startedAtMs: Long, participants: List<String> = emptyList()) =
        SessionSummary(
            sessionId = id,
            title = title,
            fileName = "$id.md",
            startedAtMs = startedAtMs,
            participants = participants,
            utteranceCount = 1,
            hasNotes = false
        )

    private val now = 1_700_000_000_000L
    private val day = 24L * 60L * 60L * 1000L
    private val sessions = listOf(
        session("today", "Acme renewal", now - day, listOf("Ana", "Ben")),
        session("week", "Standup", now - 5 * day, listOf("Ana")),
        session("old", "Planning", now - 40 * day)
    )

    @Test
    fun blankQueryKeepsEveryWindowedSession() {
        assertEquals(
            listOf("today", "week"),
            filterSessions(sessions, "", SessionDateRange.WEEK, now).map { it.sessionId }
        )
    }

    @Test
    fun searchMatchesTitleAndParticipants() {
        assertEquals(
            listOf("today", "week"),
            filterSessions(sessions, "ana", SessionDateRange.ALL, now).map { it.sessionId }
        )
        assertEquals(
            listOf("week"),
            filterSessions(sessions, "STAND", SessionDateRange.ALL, now).map { it.sessionId }
        )
    }

    @Test
    fun hashtagsRestrictToTagsWhileFreeTextCanCombinePeopleTopicsAndTitles() {
        val tagged = sessions.first().copy(tags = listOf("Security", "Renewal"))
        val library = listOf(tagged) + sessions.drop(1)
        fun search(query: String) = filterSessions(library, query, SessionDateRange.ALL, now)

        assertEquals(listOf(tagged), search(" security "))
        assertEquals(listOf(tagged), search(" ana    #SEC   acme "))
        assertEquals(listOf(tagged), search("#renewal #security"))
        assertEquals(emptyList<SessionSummary>(), search("#standup"))
        assertEquals(emptyList<SessionSummary>(), search("#security planning"))
        assertEquals(library, search("  "))
    }

    @Test
    fun tagsRespectTheSelectedDateRange() {
        val tagged = sessions.map { it.copy(tags = listOf("日本語")) }
        assertEquals(tagged.take(2), filterSessions(tagged, "#日本語", SessionDateRange.WEEK, now))
    }

    @Test
    fun monthWindowExcludesOlderMeetings() {
        assertEquals(
            listOf("today", "week"),
            filterSessions(sessions, "", SessionDateRange.MONTH, now).map { it.sessionId }
        )
        assertEquals(3, filterSessions(sessions, "", SessionDateRange.ALL, now).size)
    }
}
