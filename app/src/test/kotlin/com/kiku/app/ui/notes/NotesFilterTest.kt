package com.kiku.app.ui.notes

import com.kiku.pipeline.session.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class NotesFilterTest {
    @Test
    fun meetingsWithBothKindsOfNotesAreDiscoverableInEitherCollection() {
        val blank = SessionSummary("1", "Plan", "1.md", 0, emptyList(), 0, hasNotes = false)
        val personal = blank.copy(sessionId = "2", hasMyNotes = true)
        val summary = blank.copy(sessionId = "3", hasNotes = true)
        val both = personal.copy(sessionId = "4", hasNotes = true)
        val meetings = listOf(blank, personal, summary, both)
        assertEquals(meetings, meetings.filter(NotesFilter.ALL::includes))
        assertEquals(listOf(personal, both), meetings.filter(NotesFilter.MINE::includes))
        assertEquals(listOf(summary, both), meetings.filter(NotesFilter.SUMMARIES::includes))
    }
}
