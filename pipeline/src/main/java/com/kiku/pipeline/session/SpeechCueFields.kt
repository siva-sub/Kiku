package com.kiku.pipeline.session

import com.kiku.core.SpeechCue

/** Shared by Heard records and embedded transcript versions. Invalid cues never invalidate speech. */
internal object SpeechCueFields {
    private const val KEY = "speech_cues_ms_v1"

    fun encode(cues: List<SpeechCue>): Map<String, List<String>> = if (cues.isEmpty()) emptyMap() else
        mapOf(KEY to cues.map { cue ->
            Json.encodeFlat(mapOf("label" to cue.label, "start" to cue.startMs,
                "end" to cue.endMs, "source" to cue.source))
        })

    fun decode(raw: Map<String, String?>): List<SpeechCue> = Json.list(raw[KEY]).mapNotNull { entry ->
        val cue = Json.decodeFlat(entry) ?: return@mapNotNull null
        val label = cue["label"]?.takeIf { it in SpeechCue.labels } ?: return@mapNotNull null
        val start = cue["start"]?.toLongOrNull() ?: return@mapNotNull null
        val end = cue["end"]?.toLongOrNull() ?: return@mapNotNull null
        val source = cue["source"]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (start >= 0 && end > start) SpeechCue(label, start, end, source) else null
    }
}
