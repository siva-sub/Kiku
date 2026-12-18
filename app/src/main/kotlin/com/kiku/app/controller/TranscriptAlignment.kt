package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource

/** Same recording only. Numbers, stream side, names in the text and matching words are not identity. */
internal fun alignSpeakers(previous: List<Utterance>, next: List<Utterance>): List<Utterance> {
    val prior = previous.filter { it.audible() }.sortedBy { it.startMs }
    val tracks = next.filter { it.audible() && (it.speaker is SpeakerLabel.Remote || it.speaker is SpeakerLabel.Local) }
        .groupBy { it.speaker }
    val candidates = tracks.mapNotNull { (track, rows) ->
        consistentName(prior, rows.sortedBy { it.startMs })?.let { track to it }
    }
    // One-to-one only. A split cluster is a prompt for manual review, never an automatic merge.
    val counts = candidates.groupingBy { it.second }.eachCount()
    val matches = candidates.filter { counts[it.second] == 1 }.toMap()
    return next.map { row ->
        val label = matches[row.speaker]
        if (label == null || !row.audible()) row else row.copy(speaker = label)
    }
}

private fun Utterance.audible() = source == UtteranceSource.ASR && !hiddenByUser && droppedReason == null &&
    endMs > startMs && displayText.isNotBlank()

private fun consistentName(prior: List<Utterance>, rows: List<Utterance>): SpeakerLabel? {
    if (rows.size < 2) return null
    val votes = mutableSetOf<String>()
    var duration = 0L
    var previousEnd = -1L
    var name: SpeakerLabel? = null
    var cursor = 0
    for (row in rows) {
        if (row.startMs < previousEnd) return null
        previousEnd = row.endMs
        while (cursor < prior.size && prior[cursor].endMs <= row.startMs) cursor++
        val overlaps = prior.asSequence().drop(cursor).takeWhile { it.startMs < row.endMs }
            .filter { row.sessionId == it.sessionId && it.endMs > row.startMs }
        val source = overlaps.singleOrNull() ?: return null
        val identity = source.speaker
        val shared = minOf(source.endMs, row.endMs) - maxOf(source.startMs, row.startMs)
        val evidence = identity is SpeakerLabel.LocalParticipant || identity is SpeakerLabel.Named
        if (!evidence || name != null && name != identity || shared < 1_000 ||
            shared.toDouble() / (row.endMs - row.startMs) < 0.85) return null
        name = identity
        duration += shared
        votes += source.id
    }
    return name?.takeIf { votes.size >= 2 && duration >= 6_000 }
}
