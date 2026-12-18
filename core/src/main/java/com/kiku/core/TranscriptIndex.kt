package com.kiku.core

/**
 * The transcript as a time index: the bridge between playback position and the lines on screen.
 *
 * Built once per session and immutable, so the UI can ask "what is playing now" on every tick without
 * scanning a thousand utterances — [activeAt] is a binary search over start times. It also resolves the other
 * direction, [seekTarget], which is what makes a citation chip or a tapped line an actual seek.
 */
class TranscriptIndex(val utterances: List<Utterance>) {

    private val byId: Map<String, Utterance> = utterances.associateBy { it.id }
    private val ordered: List<Utterance> = utterances.sortedBy { it.startMs }

    /** Utterances that were dropped as echo are not part of the transcript, so they are not seek targets. */
    private val visible: List<Utterance> = ordered.filter { it.droppedReason == null }

    val isEmpty: Boolean get() = visible.isEmpty()

    /** When the last utterance stops being spoken; the minimum useful playback duration. */
    val durationMs: Long get() = visible.maxOfOrNull { it.endMs } ?: 0

    fun utterance(id: String): Utterance? = byId[id]

    /**
     * The line playing at [positionMs]: the last one that has started. A pause between utterances keeps the
     * previous line highlighted rather than blanking the view, because the reader is still listening to it.
     */
    fun activeAt(positionMs: Long): Utterance? {
        if (visible.isEmpty()) return null
        var low = 0
        var high = visible.size - 1
        var found: Utterance? = null
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (visible[mid].startMs <= positionMs) {
                found = visible[mid]
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found ?: visible.first()
    }

    /** Where tapping [id] should send playback: the utterance's own start, never the cleaned text's. */
    fun seekTarget(id: String): Long? = byId[id]?.takeIf { it.droppedReason == null }?.startMs

    /** The citation peek: the cited line plus its neighbours, so a reader can judge it in context. */
    fun window(id: String, before: Int = 1, after: Int = 2): List<Utterance> {
        val index = visible.indexOfFirst { it.id == id }
        if (index < 0) return emptyList()
        val from = (index - before).coerceAtLeast(0)
        val to = (index + after).coerceAtMost(visible.lastIndex)
        return visible.subList(from, to + 1)
    }

    /** Skip-to-next-line: the next utterance that starts after [positionMs]. */
    fun nextAfter(positionMs: Long): Utterance? = visible.firstOrNull { it.startMs > positionMs }

    /**
     * Media-player back: inside the first [RESTART_THRESHOLD_MS] of a line it steps to the previous line, past
     * that it restarts the current one. This is the convention every audio player uses, and getting it backwards
     * makes a transcript feel like it is fighting the reader.
     */
    fun previousFrom(positionMs: Long): Utterance? {
        val current = activeAt(positionMs)
        if (current != null && positionMs - current.startMs > RESTART_THRESHOLD_MS) return current
        return visible.lastOrNull { it.endMs < (current?.startMs ?: positionMs) } ?: current
    }

    /** Everything the UI needs to draw one frame of the transcript, without re-deriving it per line. */
    fun highlights(positionMs: Long, selectedId: String?): Map<String, LineHighlight> {
        val active = activeAt(positionMs)
        return visible.associate { line ->
            line.id to when {
                line.id == selectedId -> LineHighlight.SELECTED
                line.id == active?.id -> LineHighlight.ACTIVE
                line.startMs < positionMs -> LineHighlight.READ
                else -> LineHighlight.UPCOMING
            }
        }
    }

    companion object {
        /** Pressing back within a second or so restarts the line; past that it steps to the previous one. */
        const val RESTART_THRESHOLD_MS = 1_200L
    }
}
