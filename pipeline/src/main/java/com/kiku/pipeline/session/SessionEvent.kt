package com.kiku.pipeline.session

import com.kiku.core.IndexedRawWordTiming
import com.kiku.core.PartialRawWordTimings
import com.kiku.core.Perspective
import com.kiku.core.RawWordTiming
import com.kiku.core.SessionPhase
import com.kiku.core.SuggestionKind
import com.kiku.core.Utterance

/**
 * One line of the session's JSONL audit trail (ADR-0007: the store keeps what the meeting file cannot).
 *
 * A meeting file holds the reader's transcript and notes. It cannot hold *why* the app stayed quiet, which
 * suggestion was suppressed and on which axis, or who was renamed mid-meeting — and those are exactly the
 * questions a reader (and a bug report) asks afterwards. Every event names its session, so a crash mid-write
 * still attributes the records that made it to disk.
 */
sealed interface SessionEvent {
    val sessionId: String
    val atMs: Long
    val type: String

    /** Flat fields, because the store writes one JSON object per line. */
    fun fields(): Map<String, Any?>

    /** A finished utterance, with its cleanup state. */
    data class Heard(val utterance: Utterance, override val atMs: Long = utterance.endMs) : SessionEvent {
        override val sessionId: String get() = utterance.sessionId
        override val type: String get() = TYPE
        override fun fields(): Map<String, Any?> = mapOf(
            "session" to utterance.sessionId,
            "at" to atMs,
            "id" to utterance.id,
            "stream" to utterance.stream.name,
            "speaker" to utterance.speaker.storageKey,
            "speaker_display" to utterance.speaker.display,
            "speaker_person" to (utterance.speaker as? com.kiku.core.SpeakerLabel.Named)?.person?.value,
            "speaker_participant" to (utterance.speaker as? com.kiku.core.SpeakerLabel.LocalParticipant)
                ?.participant?.id,
            "speaker_participant_profile" to (utterance.speaker as? com.kiku.core.SpeakerLabel.LocalParticipant)
                ?.participant?.profileId?.value,
            "text" to utterance.text,
            "cleaned" to utterance.cleaned,
            "corrected" to utterance.correctedText,
            "hidden" to utterance.hiddenByUser,
            "source" to utterance.source.name,
            "cleanup" to utterance.cleanupStatus.name,
            "start" to utterance.startMs,
            "end" to utterance.endMs,
            "dropped" to utterance.droppedReason
        ) + timingFields(utterance) + SpeechCueFields.encode(utterance.speechCues)

        companion object { const val TYPE = "heard" }
    }

    /**
     * A surfacing decision. [shown] false means the gate withheld it and [reason] says why — the log records
     * suppressions as carefully as surfaces (ADR-0008), because "it never spoke" is otherwise unfalsifiable.
     */
    data class Gated(
        override val sessionId: String,
        override val atMs: Long,
        val angle: String,
        val kind: SuggestionKind,
        val perspective: Perspective,
        val shown: Boolean,
        val reason: String?,
        val evidenceCount: Int
    ) : SessionEvent {
        override val type: String get() = TYPE
        override fun fields(): Map<String, Any?> = mapOf(
            "session" to sessionId,
            "at" to atMs,
            "angle" to angle,
            "kind" to kind.name,
            "perspective" to perspective.name,
            "shown" to shown,
            "reason" to reason,
            "evidence" to evidenceCount
        )

        companion object { const val TYPE = "gated" }
    }

    /** A speaker was named (or un-named) mid-session; naming is retroactive, so the event records when. */
    data class Named(
        override val sessionId: String,
        override val atMs: Long,
        val label: String,
        val name: String?,
        val personId: String?
    ) : SessionEvent {
        override val type: String get() = TYPE
        override fun fields(): Map<String, Any?> = mapOf(
            "session" to sessionId,
            "at" to atMs,
            "label" to label,
            "name" to name,
            "person" to personId
        )

        companion object { const val TYPE = "named" }
    }

    /** A phase transition, so a crash has a named last-known state (Meetily's state machine, ADR-0025). */
    data class Phase(
        override val sessionId: String,
        override val atMs: Long,
        val phase: SessionPhase,
        val detail: String? = null
    ) : SessionEvent {
        override val type: String get() = TYPE
        override fun fields(): Map<String, Any?> = mapOf(
            "session" to sessionId,
            "at" to atMs,
            "phase" to phase.name,
            "detail" to detail
        )

        companion object { const val TYPE = "phase" }
    }

    companion object {
        /** Inverse of [com.kiku.core.SpeakerLabel.storageKey]; a named speaker keeps both person and name. */
        internal fun speakerLabel(
            sessionId: String,
            key: String?,
            display: String?,
            person: String?,
            participant: String?,
            participantProfile: String?
        ): com.kiku.core.SpeakerLabel =
            when {
                key == "you" -> com.kiku.core.SpeakerLabel.You
                key == "you_uncertain" -> com.kiku.core.SpeakerLabel.UncertainYou
                key == "microphone_other" -> com.kiku.core.SpeakerLabel.MicrophoneOther
                key == "them" || key == null -> com.kiku.core.SpeakerLabel.Them
                key == "unknown_speaker" -> com.kiku.core.SpeakerLabel.Unknown
                key == "overlapping_speech" -> com.kiku.core.SpeakerLabel.Overlap
                key == "unassigned:" -> com.kiku.core.SpeakerLabel.Unassigned
                key.startsWith("participant:") -> localLabel(
                    sessionId, key, display, participant, participantProfile
                )
                else -> clusterOrPerson(key, display, person)
            }

        private fun clusterOrPerson(key: String, display: String?, person: String?): com.kiku.core.SpeakerLabel =
            when {
                key.startsWith("local_") -> key.removePrefix("local_").toIntOrNull()
                    ?.takeIf { it > 0 }?.let(com.kiku.core.SpeakerLabel::Local) ?: com.kiku.core.SpeakerLabel.Unknown
                key.startsWith("person:") -> namedLabel(key.removePrefix("person:"), display, person ?: key)
                key.startsWith("maybe:") -> com.kiku.core.SpeakerLabel.Maybe(
                    com.kiku.core.SpeakerId(key.removePrefix("maybe:")),
                    display?.removePrefix("maybe ") ?: person ?: key
                )
                key.startsWith("remote_") -> com.kiku.core.SpeakerLabel.Remote(
                    key.removePrefix("remote_").toIntOrNull() ?: 1
                )
                else -> namedLabel(person ?: key, display, key)
            }

        private fun namedLabel(personId: String, display: String?, fallback: String) =
            com.kiku.core.SpeakerLabel.Named(com.kiku.core.SpeakerId(personId), display ?: fallback)

        private fun localLabel(
            sessionId: String, key: String,
            display: String?,
            participant: String?,
            participantProfile: String?
        ): com.kiku.core.SpeakerLabel.LocalParticipant {
            val id = participant ?: key.removePrefix("participant:")
            return com.kiku.core.SpeakerLabel.LocalParticipant(com.kiku.core.MeetingParticipant(
                id = id,
                sessionId = sessionId,
                displayName = display?.takeIf { it.isNotBlank() } ?: id,
                profileId = participantProfile?.let { com.kiku.core.SpeakerId(it) }
            ))
        }

        private const val FULL_CLOCK = "raw_word_times_16khz_v1"
        private const val PARTIAL_CLOCK = "partial_raw_word_times_16khz_v1"
        private const val SAMPLES_PER_MS = 16L

        private fun timingFields(utterance: Utterance): Map<String, List<String>> {
            val full = utterance.rawWordTimings
            if (full.isNotEmpty()) return mapOf(FULL_CLOCK to full.map { encodeWord(it) })
            val partial = utterance.partialRawWordTimings?.takeIf { it.fitsWindow(utterance.startMs, utterance.endMs) }
                ?: return emptyMap()
            // Use the existing flat-list encoding: a count header, then one indexed record per retained clock.
            val rows = partial.words.map { encodeWord(it.timing, it.ordinal) }
            return mapOf(PARTIAL_CLOCK to (listOf(partial.observationCount.toString()) + rows))
        }

        private fun encodeWord(timing: RawWordTiming, ordinal: Int? = null): String {
            val fields = mapOf("t" to timing.text, "s" to timing.startSample, "e" to timing.endSample)
            return Json.encodeFlat(if (ordinal == null) fields else mapOf("i" to ordinal) + fields)
        }

        private fun rawWord(word: Map<String, String?>): RawWordTiming? {
            val text = word["t"]?.takeIf { it.isNotBlank() } ?: return null
            val start = word["s"]?.toLongOrNull() ?: return null
            val end = word["e"]?.toLongOrNull() ?: return null
            return if (start >= 0 && end > start) RawWordTiming(text, start, end) else null
        }

        private fun wordTimes(field: String?): List<RawWordTiming> {
            val out = mutableListOf<RawWordTiming>()
            for (value in Json.list(field)) {
                val timing = Json.decodeFlat(value)?.let(::rawWord) ?: return emptyList()
                if (timing.startSample < (out.lastOrNull()?.startSample ?: 0)) return emptyList()
                out += timing
            }
            return out
        }

        private fun partialWordTimes(field: String?, startMs: Long, endMs: Long): PartialRawWordTimings? {
            val entries = Json.list(field)
            val count = entries.firstOrNull()?.toIntOrNull() ?: return null
            val words = (1 until entries.size).map { index ->
                val word = Json.decodeFlat(entries[index]) ?: return null
                val ordinal = word["i"]?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
                IndexedRawWordTiming(ordinal, rawWord(word) ?: return null)
            }
            return runCatching { PartialRawWordTimings(count, words) }.getOrNull()?.takeIf {
                it.fitsWindow(startMs, endMs)
            }
        }

        // Compare floor(start) and ceil(end) against the playback window without multiplying Long bounds.
        private fun PartialRawWordTimings.fitsWindow(startMs: Long, endMs: Long): Boolean =
            startMs >= 0 && endMs > startMs && words.all { (_, timing) ->
                timing.startSample / SAMPLES_PER_MS >= startMs && (timing.endSample - 1) / SAMPLES_PER_MS < endMs
            }

        internal fun heard(sessionId: String, atMs: Long, raw: Map<String, String?>): Heard? {
            val startMs = raw["start"]?.toLongOrNull() ?: 0
            val endMs = raw["end"]?.toLongOrNull() ?: atMs
            val fullClock = raw[FULL_CLOCK]
            // A claimed complete clock conflicts with sparse metadata, even if it is corrupt.
            val partialClock = if (fullClock.isNullOrEmpty()) raw[PARTIAL_CLOCK] else null
            return Heard(Utterance(
                id = raw["id"] ?: return null,
                sessionId = sessionId,
                stream = com.kiku.core.Stream.valueOf(raw["stream"] ?: "ME"),
                speaker = speakerLabel(
                    sessionId, raw["speaker"], raw["speaker_display"], raw["speaker_person"],
                    raw["speaker_participant"], raw["speaker_participant_profile"]
                ),
                text = raw["text"].orEmpty(),
                cleaned = raw["cleaned"],
                cleanupStatus = com.kiku.core.CleanupStatus.valueOf(raw["cleanup"] ?: "PENDING"),
                startMs = startMs,
                endMs = endMs,
                droppedReason = raw["dropped"],
                correctedText = raw["corrected"],
                hiddenByUser = raw["hidden"]?.toBoolean() ?: false,
                source = raw["source"]?.let { name ->
                    runCatching { com.kiku.core.UtteranceSource.valueOf(name) }.getOrNull()
                } ?: com.kiku.core.UtteranceSource.ASR,
                rawWordTimings = wordTimes(fullClock),
                partialRawWordTimings = partialWordTimes(partialClock, startMs, endMs),
                speechCues = SpeechCueFields.decode(raw)
            ), atMs)
        }

        /** Rebuilds an event from a stored line; null on an incomplete tail or unknown kind. */
        fun from(line: String): SessionEvent? {
            val raw = Json.decodeFlat(line) ?: return null
            val kind = raw["type"] ?: return null
            val sessionId = raw["session"] ?: return null
            val atMs = raw["at"]?.toLongOrNull() ?: return null
            return when (kind) {
                Heard.TYPE -> heard(sessionId, atMs, raw)
                Gated.TYPE -> Gated(
                    sessionId = sessionId,
                    atMs = atMs,
                    angle = raw["angle"].orEmpty(),
                    kind = SuggestionKind.valueOf(raw["kind"] ?: "SURFACE"),
                    perspective = Perspective.valueOf(raw["perspective"] ?: "AMBIENT"),
                    shown = raw["shown"]?.toBoolean() ?: false,
                    reason = raw["reason"],
                    evidenceCount = raw["evidence"]?.toIntOrNull() ?: 0
                )
                Named.TYPE -> Named(sessionId, atMs, raw["label"].orEmpty(), raw["name"], raw["person"])
                MeetingEditEvent.TYPE -> MeetingEditEvent.from(sessionId, atMs, raw)
                TranscriptActivation.TYPE -> TranscriptActivation.from(sessionId, atMs, raw)
                Phase.TYPE -> Phase(
                    sessionId = sessionId,
                    atMs = atMs,
                    phase = SessionPhase.valueOf(raw["phase"] ?: "IDLE"),
                    detail = raw["detail"]
                )
                else -> null
            }
        }
    }
}

internal fun SessionEvent.withKind(): Map<String, Any?> = fields() + ("type" to type)
