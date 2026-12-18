package com.kiku.pipeline.notes

import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.pipeline.query.speechContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * A deterministic digest of the exact input notes generation sees: the canonical participant names and the
 * visible utterances with their stable ids, speakers, text, timing and rendered speech cues. It is stored with a
 * note version so a later transcript or roster edit can be compared without re-running a model.
 */
object TranscriptRevision {

    fun of(transcript: List<Utterance>, participants: List<String>): String {
        val canonical = buildString {
            append(VERSION).append('\n')
            participants.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().forEach { name ->
                append("participant:").append(escape(name)).append('\n')
            }
            transcript.forEach { line ->
                append("utterance:")
                append(escape(line.id)).append('|')
                append(line.startMs).append('|')
                append(line.endMs).append('|')
                append(identity(line.speaker)).append('|')
                append(escape(line.speaker.display)).append('|')
                append(escape(line.displayText)).append('|')
                append(line.source.name).append('\n')
                val cues = speechContext(line)
                if (cues.isNotEmpty()) append("context:").append(escape(cues)).append('\n')
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun identity(label: SpeakerLabel): String = when (label) {
        is SpeakerLabel.Named -> "named:${label.person.value}"
        is SpeakerLabel.LocalParticipant -> "local:${label.participant.id}"
        SpeakerLabel.You -> "you"
        SpeakerLabel.UncertainYou -> "you_uncertain"
        SpeakerLabel.MicrophoneOther -> "microphone_other"
        SpeakerLabel.Them -> "them"
        SpeakerLabel.Unknown -> "unknown"
        SpeakerLabel.Overlap -> "overlap"
        is SpeakerLabel.Maybe -> "maybe:${label.person.value}"
        is SpeakerLabel.Remote -> "remote:${label.n}"
        is SpeakerLabel.Local -> "local:${label.n}"
        SpeakerLabel.Unassigned -> "unassigned"
    }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("|", "\\|").replace("\n", "\\n").replace("\r", "\\r")

    private const val VERSION = "kiku-transcript-v1"
}
