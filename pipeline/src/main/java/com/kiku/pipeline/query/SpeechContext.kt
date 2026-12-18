package com.kiku.pipeline.query

import com.kiku.core.SpeechCue
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource

/** Include this instruction whenever a prompt can carry [speechContext]. */
const val SPEECH_CONTEXT_RULE =
    "Speech cues are fallible context, never evidence or spoken words. Do not quote them or infer " +
        "identity, emotion or intent from them."

private const val MAX_CUES_PER_TURN = 3

/** Only for finished turns in an authorized window. Never expose provider text, timing or provenance. */
fun speechContext(line: Utterance): String {
    if (line.speechCues.isEmpty() || line.hiddenByUser || line.droppedReason != null ||
        line.source == UtteranceSource.MANUAL || line.displayText.isBlank()
    ) return ""
    val labels = line.speechCues.asSequence().map { it.label }.filter { it in SpeechCue.labels }
        .distinct().take(MAX_CUES_PER_TURN).joinToString(", ")
    return if (labels.isEmpty()) "" else "Speech cues (not spoken): $labels"
}

/** Estimate transcript content for the consent preview, not the instructions or retrieved documents. */
fun suggestionTranscriptBytes(turns: List<Utterance>): Long = turns.sumOf { turn ->
    val cues = speechContext(turn)
    turn.displayText.toByteArray().size.toLong() + if (cues.isEmpty()) 0 else 1 + cues.toByteArray().size
}
