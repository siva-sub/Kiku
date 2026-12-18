package com.kiku.app.ui.sessions

import com.kiku.pipeline.session.SessionSummary
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class SessionSort(val label: String) {
    NEWEST("Newest first"), OLDEST("Oldest first"), TITLE("Title A–Z"), MOST_LINES("Most transcript lines")
}

internal enum class SessionGrouping(val label: String) { NONE("None"), DATE("Date"), TAG("Tag") }

internal data class SessionSection(val key: String, val title: String?, val meetings: List<SessionSummary>)
internal data class SessionTagCount(val name: String, val count: Int)

// null means no filter; the empty string is a distinct, selectable bucket for meetings without tags.
internal fun tagLabel(name: String?): String = when (name) {
    null -> "All tags"
    "" -> "Untagged"
    else -> "#$name"
}

private val tagOrder = compareBy<String> { it.isEmpty() }.then(String.CASE_INSENSITIVE_ORDER)

private fun SessionSummary.tagNames() = tags.map { it.trim().removePrefix("#").trim() }
    .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.ifEmpty { listOf("") }

/** Count meetings rather than occurrences, retaining the first spelling of each tag. */
internal fun sessionTagCounts(sessions: List<SessionSummary>): List<SessionTagCount> {
    val counts = sortedMapOf<String, Int>(tagOrder)
    for (meeting in sessions) {
        for (name in meeting.tagNames()) counts[name] = (counts[name] ?: 0) + 1
    }
    return counts.map { (name, count) -> SessionTagCount(name, count) }
}

/** Apply the exact tag facet after text/date filtering. Preserve library order on timestamp ties. */
internal fun organizeSessions(
    sessions: List<SessionSummary>,
    sort: SessionSort = SessionSort.NEWEST,
    grouping: SessionGrouping = SessionGrouping.NONE,
    tag: String? = null,
    zone: ZoneId = ZoneId.systemDefault()
): List<SessionSection> {
    val filtered = if (tag == null) sessions else sessions.filter { meeting ->
        meeting.tagNames().any { it.equals(tag, ignoreCase = true) }
    }
    if (filtered.isEmpty()) return emptyList()
    val newest = compareByDescending<SessionSummary> { it.startedAtMs }
    val sorted = filtered.sortedWith(when (sort) {
        SessionSort.NEWEST -> newest
        SessionSort.OLDEST -> compareBy { it.startedAtMs }
        SessionSort.TITLE -> compareBy<SessionSummary, String>(String.CASE_INSENSITIVE_ORDER) { it.title.trim() }
            .then(newest)
        SessionSort.MOST_LINES -> compareByDescending<SessionSummary> { it.utteranceCount }.then(newest)
    })
    return when (grouping) {
        SessionGrouping.NONE -> listOf(SessionSection("all", null, sorted))
        SessionGrouping.DATE -> {
            val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            val days = sorted.groupBy { Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate() }
            val keys = if (sort == SessionSort.OLDEST) days.keys.sorted() else days.keys.sortedDescending()
            keys.map { day -> SessionSection(day.toString(), formatter.format(day), days.getValue(day)) }
        }
        SessionGrouping.TAG -> {
            // One card per meeting. An exact filter promotes a secondary tag to the section title.
            sorted.groupByTo(sortedMapOf(tagOrder)) { tag ?: it.tagNames().first() }
                .map { (name, meetings) -> SessionSection(name.lowercase(), tagLabel(name), meetings) }
        }
    }
}
