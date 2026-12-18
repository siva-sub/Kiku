package com.kiku.app.ui.sessions

import com.kiku.pipeline.session.SessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SessionOrganizationTest {
    private val midnight = Instant.parse("2026-06-01T16:00:00Z").toEpochMilli()
    private val library = listOf(
        session("a", "beta", -1, 12, "Security", "Q4 budget", "SECURITY"),
        session("b", "Archive", 1, 0),
        session("c", "alpha", 0, 5, "#Q4 Budget", "Security"),
        session("d", "Closed", 1, 5, "Q4 budget review"),
    )

    @Test fun defaultOrderRetainsTiesAndHasNoHeading() {
        val section = organizeSessions(library).single()
        assertNull(section.title)
        assertEquals(listOf("b", "d", "c", "a"), section.ids())
    }

    @Test fun sortByTitleDateAndTranscriptSizeDoNotMutateTheSource() {
        fun ids(sort: SessionSort) = organizeSessions(library, sort).single().ids()
        assertEquals(listOf("a", "c", "b", "d"), ids(SessionSort.OLDEST))
        assertEquals(listOf("c", "b", "a", "d"), ids(SessionSort.TITLE))
        assertEquals(listOf("a", "d", "c", "b"), ids(SessionSort.MOST_LINES))
        assertEquals(listOf("a", "b", "c", "d"), library.map { it.sessionId })
    }

    @Test fun calendarSectionsRespectLocalMidnightAndSortWithinTheDay() {
        val zone = ZoneId.of("Asia/Singapore")
        val groups = organizeSessions(library, SessionSort.TITLE, SessionGrouping.DATE, zone = zone)
        assertEquals(listOf("2026-06-02", "2026-06-01"), groups.map { it.key })
        assertEquals(listOf("c", "b", "d"), groups.first().ids())
        val oldest = organizeSessions(library, SessionSort.OLDEST, SessionGrouping.DATE, zone = zone)
        assertEquals(listOf("a"), oldest.first().ids())
        assertEquals(1, organizeSessions(library, grouping = SessionGrouping.DATE, zone = ZoneId.of("UTC")).size)
    }

    @Test fun everyMeetingAppearsOnceUnderItsLeadingTagWithUntaggedLast() {
        val groups = organizeSessions(library, grouping = SessionGrouping.TAG)
        assertEquals(listOf("#Q4 Budget", "#Q4 budget review", "#Security", "Untagged"), groups.map { it.title })
        assertEquals(listOf("c", "d", "a", "b"), groups.flatMap { it.ids() })
        assertEquals(4, groups.map { it.key }.distinct().size)
    }

    @Test fun tagPickerCountsAllTagsOncePerMeetingAndCombinesWithExistingSearch() {
        val counts = sessionTagCounts(library)
        assertEquals(listOf("Q4 budget", "Q4 budget review", "Security", ""), counts.map { it.name })
        assertEquals(listOf(2, 1, 2, 1), counts.map { it.count })
        val filtered = filterSessions(library, "Ana #sec", SessionDateRange.WEEK, midnight + 10)
        val group = organizeSessions(filtered, grouping = SessionGrouping.TAG, tag = "Q4 budget").single()
        assertEquals("#Q4 budget", group.title)
        assertEquals(listOf("c", "a"), group.ids())
        assertEquals(listOf("b"), organizeSessions(library, tag = "").single().ids())
        assertEquals(0, organizeSessions(library, tag = "Q4").size)
    }

    private fun SessionSection.ids() = meetings.map { it.sessionId }

    private fun session(id: String, title: String, offset: Long, lines: Int, vararg tags: String) =
        SessionSummary(id, title, "$id.md", midnight + offset, listOf("Ana"), lines, false, tags.toList())
}
