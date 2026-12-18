package com.kiku.app.ui.live

import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource

/** Visual grouping only: retain every ID, timestamp, correction and evidence anchor in the source. */
internal fun readingGroups(turns: List<Utterance>): List<List<Utterance>> {
    val result = mutableListOf<MutableList<Utterance>>()
    var group: MutableList<Utterance>? = null
    for (turn in turns.associateBy { it.id }.values.sortedBy { it.startMs }) {
        if (turn.hiddenByUser || turn.droppedReason != null || turn.displayText.isBlank()) {
            group = null
            continue
        }
        if (group == null || !group.canAppend(turn)) {
            group = mutableListOf()
            result.add(group)
        }
        group.add(turn)
    }
    return result
}

private fun List<Utterance>.canAppend(turn: Utterance): Boolean {
    val previous = last()
    if (previous.sessionId != turn.sessionId || previous.stream != turn.stream || previous.speaker != turn.speaker) {
        return false
    }
    if (turn.source == UtteranceSource.MANUAL || previous.source == UtteranceSource.MANUAL) return false
    val identified = when (turn.speaker) {
        SpeakerLabel.You, is SpeakerLabel.Remote, is SpeakerLabel.Named, is SpeakerLabel.Local,
        is SpeakerLabel.LocalParticipant -> true
        else -> false
    }
    return identified && size < 4 && turn.startMs - previous.endMs in 0L..1_600L &&
        turn.endMs - first().startMs <= 22_000L && sumOf { it.displayText.length } + turn.displayText.length <= 280
}

/** Highlight changes only. A common prefix is not a claim about recognition confidence. */
internal fun stableBoundary(previous: String, current: String): Int {
    val prefix = current.commonPrefixWith(previous)
    val boundary = prefix.indexOfLast { it.isWhitespace() || it.isIdeographic() || it in "，。！？、.,!?" }
    return boundary + 1
}

private fun Char.isIdeographic() = this in '㐀'..'鿿' || this in '぀'..'ヿ'

internal data class LiveBlock(val lines: List<Utterance>, val concurrent: Boolean)

/** Keep ordinary paragraphs, but never fold a simultaneous row into its speaker’s previous sentence. */
internal fun liveBlocks(turns: List<Utterance>): List<LiveBlock> = buildList {
    val groups = readingGroups(turns)
    val ordered = groups.flatten()
    var index = 0
    var through = 0L
    var collision: MutableList<Utterance>? = null
    for (group in groups) {
        var ordinary: MutableList<Utterance>? = null
        for (row in group) {
            val next = ordered.getOrNull(++index)
            if (row.startMs >= through) collision = null
            if (collision == null && next != null && next.startMs < row.endMs) {
                collision = mutableListOf()
                add(LiveBlock(collision, true))
            }
            if (collision != null) {
                collision.add(row)
                through = maxOf(through, row.endMs)
                ordinary = null
            } else {
                if (ordinary == null) {
                    ordinary = mutableListOf()
                    add(LiveBlock(ordinary, false))
                }
                ordinary.add(row)
            }
        }
    }
}
