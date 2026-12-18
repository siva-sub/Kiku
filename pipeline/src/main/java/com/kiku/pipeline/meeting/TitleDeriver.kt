package com.kiku.pipeline.meeting

import com.kiku.core.DerivedTitle
import com.kiku.core.SpeakerLabel
import com.kiku.core.TitleSource
import com.kiku.core.Utterance

/**
 * Derives a meeting title without asking the reader (ADR-0016, amended by ADR-0027 to use participants).
 *
 * Pure and testable: no model, no clock, no I/O. The rejected alternatives are returned too, so the "auto" chip
 * can explain itself in one tap instead of leaving a surprising title unexplained.
 */
object TitleDeriver {

    data class Inputs(
        /** A title the reader typed. Always wins and is never replaced. */
        val manualTitle: String? = null,
        /** `CalendarContract` event title, when the session came from a calendar event. */
        val calendarTitle: String? = null,
        /** `ConversationState.currentTopic`, maintained for free by the suggestion pipeline. */
        val currentTopic: String? = null,
        /** A transcript subject can fill in or qualify the live tracker’s keyword. */
        val transcriptTopic: String? = null,
        /** Identified participants, owner excluded, in first-heard order. */
        val participants: List<String> = emptyList()
    )

    /** Topics that name the format rather than the subject: useless as a title on their own. */
    private val genericTopics = setOf("meeting", "call", "sync", "chat", "huddle", "standup", "1:1", "one", "on",
        "team", "weekly", "daily", "monthly", "update", "check-in", "catch-up", "conversation", "discussion",
        "mesyuarat", "கூட்டம்", "会议", "會議")

    private fun String.hasSubject() = lowercase().split(' ').any { it.isNotBlank() && it !in genericTopics }

    fun derive(inputs: Inputs): DerivedTitle {
        val rejected = mutableListOf<DerivedTitle>()

        inputs.manualTitle?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return DerivedTitle(it, TitleSource.USER)
        }

        // A calendar title already names the subject; participants are appended by the calendar itself.
        inputs.calendarTitle?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return DerivedTitle(it, TitleSource.CALENDAR)
        }

        val topic = inputs.currentTopic?.trim()?.takeIf { it.isNotEmpty() }
        val names = inputs.participants.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val transcript = inputs.transcriptTopic?.trim()?.takeIf { it.hasSubject() }
        // Expand “Budget” to “Q4 budget”, but never replace a useful live topic with an unrelated phrase.
        val chosen = topic?.takeIf { it.hasSubject() }?.takeUnless { live ->
            transcript != null && transcript.length > live.length && transcript.split(' ').any { it.equals(live, true) }
        } ?: transcript
        if (topic != null && topic != chosen) rejected += DerivedTitle(topic, TitleSource.TOPIC)
        if (chosen != null) {
            val text = withParticipants(chosen, names)?.text ?: chosen
            if (text != chosen) rejected += DerivedTitle(chosen, TitleSource.TOPIC)
            return DerivedTitle(text, TitleSource.TOPIC, rejected)
        }

        if (names.isNotEmpty()) {
            return DerivedTitle("Meeting with ${names.joinToString(", ")}", TitleSource.PARTICIPANTS, rejected)
        }

        return DerivedTitle("Meeting", TitleSource.FALLBACK, rejected)
    }

    /** Rebuild only titles owned by the pipeline, not a legacy import with no provenance. */
    internal fun afterEdit(previous: DerivedTitle?, turns: List<Utterance>, roster: List<String>): DerivedTitle {
        if (previous != null) {
            if (previous.source == TitleSource.USER || previous.source == TitleSource.CALENDAR) return previous
            if (previous.source == TitleSource.FALLBACK && previous.text != "Meeting") return previous
        }
        val visible = turns.filter { !it.hiddenByUser && it.droppedReason == null && it.displayText.isNotBlank() }
        val names = visible.mapNotNull { turn ->
            when (val speaker = turn.speaker) {
                is SpeakerLabel.Named -> speaker.name
                is SpeakerLabel.LocalParticipant -> speaker.participant.displayName
                else -> null
            }
        }.distinct()
        val exclude = (roster + names).toSet()
        val topic = TitleTopicExtractor.from(visible, exclude) ?: previous?.takeIf { it.source == TitleSource.TOPIC }
            ?.text?.substringBefore(" — ")?.let { prior ->
                // A single keyword from the live tracker may still be backed by a visible mention.
                TitleTopicExtractor.tags(visible.asSequence().map { it.displayText }, exclude)
                    .firstOrNull { it.equals(prior, ignoreCase = true) }
            }
        return derive(Inputs(transcriptTopic = topic, participants = names))
    }

    /** "Acme renewal" + [Ana, Ben] → "Acme renewal — Ana, Ben"; null when there is nothing to add. */
    private fun withParticipants(title: String, participants: List<String>): DerivedTitle? {
        val names = participants.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (names.isEmpty()) return null
        val joined = names.take(MAX_NAMES).joinToString(", ")
        val suffix = if (names.size > MAX_NAMES) ", +${names.size - MAX_NAMES}" else ""
        return DerivedTitle("$title — $joined$suffix", TitleSource.PARTICIPANTS)
    }

    /** Long participant lists must not produce a title that no tab bar can show. */
    private const val MAX_NAMES = 3
}
