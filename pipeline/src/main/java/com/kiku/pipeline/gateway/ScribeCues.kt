package com.kiku.pipeline.gateway

import com.kiku.core.SpeechCue

/** Only typed Scribe audio events reach this allowlist. A cue belongs to a time, not an identity. */
internal object ScribeCues {
    private const val MAX_GAP_MS = 500L

    fun label(raw: String?): String? {
        val name = raw?.trim()?.lowercase()?.removeSurrounding("(", ")")
            ?.removeSurrounding("[", "]")?.trim() ?: return null
        return when (name) {
            "whisper", "whispers" -> "whispering"
            "laugh", "laughs", "laughing", "chuckle", "chuckles", "chuckling" -> "laughter"
            "sigh", "sighs" -> "sighing"
            "cough", "coughs" -> "coughing"
            "sneeze", "sneezes" -> "sneezing"
            "clears throat", "clearing throat" -> "throat clearing"
            "gasp", "gasps" -> "gasping"
            "breath", "breathes" -> "breathing"
            "shout", "shouts" -> "shouting"
            "clapping" -> "applause"
            else -> name.takeIf { it in SpeechCue.labels }
        }
    }

    /** Prefer overlap to proximity. Ambiguous boundaries, distant sounds and mismatched speakers stay unassigned. */
    fun attach(turns: List<AsrTurn>, events: List<AsrTurn>): List<AsrTurn> {
        if (events.isEmpty()) return turns
        val cues = mutableMapOf<Int, MutableList<SpeechCue>>()
        var first = 0
        for (event in events.distinct().sortedBy { it.startMs }) {
            while (first < turns.size && turns[first].endMs + MAX_GAP_MS < event.startMs) first++
            val index = nearest(turns, first, event) ?: continue
            cues.getOrPut(index) { mutableListOf() } += SpeechCue(event.text, event.startMs, event.endMs, "ElevenLabs")
        }
        return turns.mapIndexed { index, turn -> turn.copy(speechCues = cues[index].orEmpty()) }
    }

    private fun nearest(turns: List<AsrTurn>, first: Int, event: AsrTurn): Int? {
        var best: Int? = null
        var distance = MAX_GAP_MS + 1
        for (index in first until turns.size) {
            val turn = turns[index]
            if (turn.startMs > event.endMs + MAX_GAP_MS) return best
            if (event.speaker != null && turn.speaker != event.speaker) continue
            val gap = maxOf(-1L, turn.startMs - event.endMs, event.startMs - turn.endMs)
            if (gap < distance) {
                best = index
                distance = gap
            } else if (gap == distance) best = null
        }
        return best
    }
}
