package com.kiku.app.ui.live

import com.kiku.app.controller.AppSnapshot
import com.kiku.core.CaptureTier
import com.kiku.core.Stream

internal val Stream.inputLabel: String get() = when (this) {
    Stream.ME -> "Microphone"
    Stream.THEM -> "System audio"
}

/** A single imported or mixed file also uses THEM. Only a retained microphone proves separate replay inputs. */
internal val AppSnapshot.showSpeechInputs: Boolean
    get() = when {
        speechDrafts.size > 1 -> true
        !importingAudio -> captureTier != CaptureTier.MIC_ONLY
        !reprocessing -> false
        else -> Stream.ME in speechDrafts || pendingSpeech.any { it.stream == Stream.ME } ||
            transcript.any { it.stream == Stream.ME }
    }

internal data class LiveDraft(val id: String?, val text: String, val stream: Stream?)

/** Keep a stable place per input. The one-line floating preview is only a fallback for older producers. */
internal fun AppSnapshot.liveDrafts(showInputs: Boolean = showSpeechInputs): List<LiveDraft> {
    if (speechDrafts.isEmpty()) {
        return if (provisional.isBlank()) emptyList() else listOf(LiveDraft(provisionalId, provisional, null))
    }
    return Stream.entries.mapNotNull { stream ->
        val draft = speechDrafts[stream] ?: return@mapNotNull null
        LiveDraft(draft.id, draft.text, stream.takeIf { showInputs })
    }
}

/** Count sealed segments, not partial revisions. A start time is not a measurement of decoder latency. */
internal val AppSnapshot.speechBacklog: String?
    get() = when (val count = pendingSpeech.size) {
        0 -> null
        1 -> "1 draft pending"
        else -> if (importingAudio) "$count drafts pending" else "$count drafts pending · Live text may lag"
    }
