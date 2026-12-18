package com.kiku.app.controller

import com.kiku.core.Utterance
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage

internal val SpeechStage.caption: String get() = when (this) {
    SpeechStage.FINALIZING -> "Finalizing draft"
    SpeechStage.CHECKING -> "Checking voices"
    SpeechStage.SEPARATING -> "Overlap · Separating voices"
    SpeechStage.RETRYING -> "Overlap · Second pass"
}

/** A sealed draft and the next streaming draft can be on screen at the same time. */
internal fun AppSnapshot.showProgress(step: SpeechProgress): AppSnapshot {
    val same = step.id == provisionalId
    val previous = pendingSpeech.firstOrNull { it.id == step.id }
    val text = step.text.ifBlank { previous?.text ?: if (same) provisional else "" }
    val entry = step.copy(text = text)
    val pending = if (previous == null) (pendingSpeech + entry).sortedBy { it.startMs }
        else pendingSpeech.map { if (it.id == step.id) entry else it }
    return copy(pendingSpeech = pending, provisional = if (same) "" else provisional,
        provisionalId = if (same) null else provisionalId)
}

/** The VAD ID contains the session, stream and sample offset. Never concatenate ASR hypotheses. */
internal fun AppSnapshot.previewSpeech(id: String, text: String): AppSnapshot = when {
    text.isNotBlank() -> copy(provisionalId = id, provisional = text)
    provisionalId == id -> copy(provisionalId = null, provisional = "")
    else -> this
}

/** Older worker output must not clear the next turn, even across an overlap split or API speaker change. */
internal fun AppSnapshot.commitSpeech(rows: List<Utterance>, id: String): AppSnapshot {
    val base = id.substringBefore("/source-").substringBefore("/turn-")
    val updated = copy(transcript = rows, pendingSpeech = pendingSpeech.filterNot { it.id == base })
    return if (base == provisionalId) updated.copy(provisional = "", provisionalId = null) else updated
}
