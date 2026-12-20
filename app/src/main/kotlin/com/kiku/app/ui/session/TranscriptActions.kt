package com.kiku.app.ui.session

import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource

/** Reading, navigation, find and batch changes all use the same visible, ordered turns. */
internal fun readableTurns(lines: List<Utterance>): List<Utterance> = lines.filter {
    it.droppedReason == null && !it.hiddenByUser && it.displayText.isNotBlank()
}

internal fun selectedTurns(shown: List<Utterance>, ids: Set<String>) = shown.filter { it.id in ids }

internal fun selectAllOrNone(shown: List<Utterance>, ids: Set<String>): Set<String> =
    if (shown.all { it.id in ids }) emptySet() else shown.mapTo(linkedSetOf()) { it.id }

internal fun extendSelection(shown: List<Utterance>, ids: Set<String>): Set<String> {
    val first = shown.indexOfFirst { it.id in ids }
    if (first < 0) return emptySet()
    val last = shown.indexOfLast { it.id in ids }
    return shown.subList(first, last + 1).mapTo(linkedSetOf()) { it.id }
}

internal fun copiedWords(lines: List<Utterance>): String = lines.joinToString("\n") { it.displayText }

internal fun findTurns(shown: List<Utterance>, query: String): List<Utterance> {
    val term = query.trim()
    if (term.isEmpty()) return emptyList()
    return shown.filter { it.displayText.contains(term, ignoreCase = true) }
}

internal fun inputLabel(line: Utterance): String = when (line.source) {
    UtteranceSource.MANUAL -> "Added by hand"
    UtteranceSource.IMPORTED -> "Imported"
    UtteranceSource.ASR -> if (line.stream == Stream.ME) "Microphone" else "Phone audio"
}

internal fun sourceCounts(shown: List<Utterance>): Pair<Int, Int> {
    val captured = shown.filter { it.source == UtteranceSource.ASR }
    val room = captured.count { it.stream == Stream.ME }
    return room to captured.size - room
}
