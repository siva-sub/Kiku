package com.kiku.app.ui.sessions

import com.kiku.pipeline.session.SessionSummary

enum class SessionDateRange(val label: String, val days: Int?) {
    ALL("All", null),
    WEEK("7 days", 7),
    MONTH("30 days", 30)
}

/** A #term searches tags only. Other words can match across title, speakers and tags in any order. */
fun filterSessions(
    sessions: List<SessionSummary>,
    query: String,
    range: SessionDateRange,
    nowMs: Long
): List<SessionSummary> {
    val terms = query.trim().split(Regex("""\s+""")).filter { it.isNotBlank() }
    val cutoff = range.days?.let { days -> nowMs - days * 24L * 60L * 60L * 1000L }
    return sessions.filter { session ->
        (cutoff == null || session.startedAtMs >= cutoff) && terms.all { term ->
            val tag = term.removePrefix("#")
            session.tags.any { it.contains(tag, ignoreCase = true) } ||
                (term == tag && (session.title.contains(term, ignoreCase = true) ||
                    session.participants.any { it.contains(term, ignoreCase = true) }))
        }
    }
}
