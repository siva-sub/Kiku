package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.SpeechProgress
import com.kiku.pipeline.asr.SpeechStage

/** One live hypothesis, never a journal entry or speaker claim. */
data class SpeechDraft(val id: String, val text: String)

internal val SpeechStage.caption: String get() = when (this) {
    SpeechStage.FINALIZING -> "Finalizing draft"
    SpeechStage.CHECKING -> "Checking voices"
    SpeechStage.SEPARATING -> "Overlap · Separating voices"
    SpeechStage.RETRYING -> "Overlap · Second pass"
}

/** A sealed draft and the next streaming draft can be on screen at the same time. */
internal fun AppSnapshot.showProgress(step: SpeechProgress): AppSnapshot {
    val previous = pendingSpeech.firstOrNull { it.id == step.id }
    val active = speechDrafts.entries.firstOrNull { it.value.id == step.id }
    if (previous == null && active == null && hasCommitted(step.id)) return this
    val prior = previous?.text ?: active?.value?.text ?: if (step.id == provisionalId) provisional else ""
    val text = step.text.withDraftTail(prior)
    val entry = step.copy(text = text, stream = step.stream ?: previous?.stream ?: active?.key)
    val pending = if (previous == null) (pendingSpeech + entry).sortedBy { it.startMs }
        else pendingSpeech.map { if (it.id == step.id) entry else it }
    return copy(pendingSpeech = pending).withoutDraft(step.id)
}

/** The transcript gets one draft per stream. The smaller overlay still gets just the latest change. */
internal fun AppSnapshot.previewSpeech(stream: Stream, id: String, text: String): AppSnapshot {
    val current = speechDrafts[stream]
    if (text.isBlank()) return if (current?.id == id) withoutDraft(id) else this
    // A late preview can supply missing words, but cannot reopen a sealed turn over the next speaker.
    val pending = pendingSpeech.firstOrNull { it.id == id }
    if (pending != null) {
        if (pending.text.isNotBlank() || (pending.stream != null && pending.stream != stream)) return this
        return showProgress(pending.copy(text = text, stream = stream))
    }
    if (current?.id != id && hasCommitted(id)) return this
    val draft = SpeechDraft(id, if (current?.id == id) text.withDraftTail(current.text) else text)
    if (draft == current) return this
    return copy(speechDrafts = speechDrafts + (stream to draft), provisionalId = id, provisional = draft.text)
}

/** A decoder replay can momentarily return only a prefix. Never splice hypotheses or freeze a word correction. */
private fun String.withDraftTail(prior: String): String {
    if (isBlank()) return prior
    val prefix = trimEnd()
    if (prefix.length >= prior.length || !prior.startsWith(prefix)) return this
    val boundary = prefix.length
    return if (prior[boundary].isWhitespace() || Character.isIdeographic(prior.codePointAt(boundary))) prior else this
}

/** Check only when opening a draft or a pending row, not on every streaming revision. */
private fun AppSnapshot.hasCommitted(id: String): Boolean {
    return transcript.asReversed().any { it.id.startsWith(id) && it.id.speechSpanKey() == id }
}

/** The same pending span can yield separated sources, provider turns or a single unsplit row. */
internal fun String.speechSpanKey(): String = substringBefore("/source-").substringBefore("/turn-")

/** Replace a readable draft with the whole result atomically, not just its first speaker. */
internal fun AppSnapshot.commitSpeech(
    rows: List<Utterance>, id: String, lastForSpan: Boolean = true
): AppSnapshot {
    val base = id.speechSpanKey()
    // A wordless progress row can stay alongside early results without repeating what the reader sees.
    if (!lastForSpan) return if (hasWordsFor(base)) this else copy(transcript = rows)
    val updated = copy(transcript = rows, pendingSpeech = pendingSpeech.filterNot { it.id == base })
    return updated.withoutDraft(base)
}

private fun AppSnapshot.hasWordsFor(id: String) = provisionalId == id || speechDrafts.values.any { it.id == id } ||
    pendingSpeech.any { it.id == id && it.text.isNotBlank() }

private fun AppSnapshot.withoutDraft(id: String): AppSnapshot {
    val remaining = speechDrafts.filterValues { it.id != id }
    if (remaining.size == speechDrafts.size && provisionalId != id) return this
    val other = remaining.values.singleOrNull()
    return copy(speechDrafts = remaining, provisionalId = other?.id, provisional = other?.text.orEmpty())
}

private val AppSnapshot.hasDrafts: Boolean
    get() = speechDrafts.isNotEmpty() || pendingSpeech.isNotEmpty() || provisional.isNotEmpty() || provisionalId != null

/** A paused recognizer can still finish an in-flight check. Never reopen its preview or drop committed rows. */
internal fun AppSnapshot.reconcileSpeech(previousSession: String?): AppSnapshot = when {
    liveSessionId != previousSession || (speechQueued && hasDrafts) -> copy(provisional = "", provisionalId = null,
        speechDrafts = emptyMap(), pendingSpeech = emptyList())
    provisional.isEmpty() && speechDrafts.isNotEmpty() -> copy(speechDrafts = emptyMap(), provisionalId = null)
    else -> this
}
