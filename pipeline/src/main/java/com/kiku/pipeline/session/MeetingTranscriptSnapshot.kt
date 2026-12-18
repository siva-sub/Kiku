package com.kiku.pipeline.session

import com.kiku.core.Utterance

/**
 * The exact notes input and its digest, read under the session store's lock so a concurrent correction cannot
 * produce a transcript from one revision and participants from another (ADR-0028).
 */
data class MeetingTranscriptSnapshot(
    val transcript: List<Utterance>,
    val participants: List<String>,
    val revision: String
)
