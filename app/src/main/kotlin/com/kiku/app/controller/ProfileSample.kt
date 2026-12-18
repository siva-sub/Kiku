package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.app.security.VoiceprintStore
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Playback bounds in an existing meeting recording, never a copy of the audio or an enrolment take. */
data class ProfileSample(val file: File, val startMs: Long, val endMs: Long)

private const val MIN_MS = 1_500L
private const val MAX_MS = 5_000L

internal suspend fun AppEnvironment.profileSample(profileId: String): ProfileSample? = withContext(Dispatchers.IO) {
    val person = snapshot.value.profiles.singleOrNull { it.id.value == profileId }?.id ?: return@withContext null
    store.profileSample(person, voices) {
        val state = snapshot.value
        RuntimeBudget.anyCaptureActive(this@profileSample) || state.importingAudio || state.reprocessing ||
            state.profiles.none { it.id == person } || capture.state.value.phase in setOf(
                CapturePhase.PREPARED, CapturePhase.RECORDING, CapturePhase.PAUSED, CapturePhase.STOPPING
            )
    }
}

/** Look up on demand, newest first. Serialize each projection with reader edits, archive and trash. */
internal suspend fun SessionStore.profileSample(
    person: SpeakerId, voices: VoiceprintStore, busy: () -> Boolean
): ProfileSample? {
    fun present() = runCatching { voices.load(person) }.getOrNull() != null
    if (busy() || !present()) return null
    for (meeting in availableForAi()) {
        currentCoroutineContext().ensureActive()
        if (busy()) return null
        synchronized(this) {
            // Missing or damaged history must not fall back to names in the markdown.
            val sample = runCatching { sampleFrom(meeting, person) }.getOrNull()
            if (sample != null) return sample.takeIf { present() && !busy() }
        }
    }
    return null
}

private fun SessionStore.sampleFrom(meeting: SessionSummary, person: SpeakerId): ProfileSample? {
    val id = meeting.sessionId
    if (!isActive(meeting)) return null
    val audio = recordingFile(id) ?: return null

    // Hidden speech and echoes still occupy the recording. A superseded decode is not another voice.
    val rows = transcript(id, includeHidden = true).filterNot {
        !it.hiddenByUser && it.droppedReason == "superseded by the accurate pass"
    }
    val candidates = isolatedTurns(rows, person)
    if (candidates.isEmpty()) return null
    val duration = metadata(id)?.takeIf { it.isFinished }?.durationMs ?: return null
    // Assigning a participant to an explicitly mixed turn cannot separate the voices on disk.
    val mixed = events(id).asSequence().flatMap { it.recordedTurns() }
        .filter { it.speaker == SpeakerLabel.Overlap }.toList()
    val turn = candidates.asReversed().filter { row ->
        row.endMs <= duration && mixed.none { it.startMs < row.endMs && it.endMs > row.startMs }
    }.minWithOrNull(compareBy(
        { row -> row.speechCues.any { it.startMs < row.endMs && it.endMs > row.startMs } },
        { it.endMs - it.startMs > MAX_MS }
    )) ?: return null
    return ProfileSample(audio, turn.startMs, turn.startMs + minOf(MAX_MS, turn.endMs - turn.startMs))
}

private fun isolatedTurns(rows: List<Utterance>, person: SpeakerId): List<Utterance> {
    var through = 0L
    return rows.filterIndexed { index, row ->
        val isolated = row.startMs >= through && row.endMs <= (rows.getOrNull(index + 1)?.startMs ?: Long.MAX_VALUE)
        through = maxOf(through, row.endMs)
        isolated && row.endMs > row.startMs && row.endMs - row.startMs >= MIN_MS && row.belongsTo(person)
    }
}

private fun SessionStore.recordingFile(id: String): File? {
    val directory = audioDirectory(id).toPath()
    if (Files.isSymbolicLink(directory.parent.parent) || Files.isSymbolicLink(directory.parent) ||
        !Files.isDirectory(directory, NOFOLLOW_LINKS)) return null
    return directory.toFile().listFiles()?.filter {
        (it.extension == "m4a" || it.extension == "wav") && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) &&
            it.canRead() && it.length() > 0
    }?.minByOrNull { it.extension }
}

/** Reruns store their original Heard records inside the version event. Use only as a veto, never for identity. */
private fun SessionEvent.recordedTurns(): Sequence<Utterance> {
    if (this is SessionEvent.Heard) return sequenceOf(utterance)
    val nested = fields()["lines"] as? List<*> ?: return emptySequence()
    return nested.asSequence().filterIsInstance<String>().mapNotNull {
        (SessionEvent.from(it) as? SessionEvent.Heard)?.utterance
    }
}

private fun Utterance.belongsTo(person: SpeakerId): Boolean {
    if (hiddenByUser || droppedReason != null) return false
    if (source != UtteranceSource.ASR || displayText.isBlank()) return false
    return when (val label = speaker) {
        is SpeakerLabel.Named -> label.person == person
        is SpeakerLabel.LocalParticipant -> label.participant.profileId == person
        else -> false // In particular, “You” carries no historical owner id.
    }
}
