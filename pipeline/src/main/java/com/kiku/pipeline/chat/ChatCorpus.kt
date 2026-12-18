package com.kiku.pipeline.chat

import com.kiku.core.Utterance
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatScopeSnapshot
import com.kiku.pipeline.query.speechContext
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionSummary

/**
 * Bounds on a library scan. The numbers are a memory/prompt guard, not a quality claim: when any of them is
 * hit the coverage says so and the answer is told the search was incomplete.
 */
data class ChatCorpusLimits(
    val maxMeetings: Int = 100,
    val maxPassages: Int = 2_000,
    val maxPassageChars: Int = 600,
    val maxNotesPassagesPerMeeting: Int = 8,
    val maxTotalChars: Int = 200_000
) {
    init {
        require(maxMeetings > 0) { "maxMeetings must be positive" }
        require(maxPassages > 0) { "maxPassages must be positive" }
        require(maxPassageChars > 0) { "maxPassageChars must be positive" }
        require(maxNotesPassagesPerMeeting > 0) { "maxNotesPassagesPerMeeting must be positive" }
        require(maxTotalChars > 0) { "maxTotalChars must be positive" }
    }
}

/** One indexed unit plus the text BM25 scores. The citation is what an answer may name. */
data class ChatPassage(val citation: ChatCitation, val searchText: String, val context: String = "")

/** Keep legacy hashes for plain speech. A metadata-only change invalidates a frozen cue too. */
internal fun transcriptHash(line: Utterance): String {
    val context = speechContext(line)
    return if (context.isEmpty()) ChatDigest.sha256(line.displayText)
    else ChatDigest.revision("speech-context-v1", line.displayText, context)
}

/** How much of the requested scope the bounded scan actually covered. */
data class ChatCorpusCoverage(
    val requestedMeetingCount: Int,
    val scannedMeetingCount: Int,
    val indexedPassageCount: Int,
    val truncated: Boolean,
    val omittedMeetingIds: List<String> = emptyList(),
    val missingMeetingIds: List<String> = emptyList()
) {
    val complete: Boolean get() = !truncated && omittedMeetingIds.isEmpty() && missingMeetingIds.isEmpty()
}

data class ChatCorpus(
    val passages: List<ChatPassage>,
    val coverage: ChatCorpusCoverage,
    val revision: String
)

/**
 * Builds the chat corpus from the reader-facing projection only (ADR-0029): visible transcript turns and the
 * reader's own My notes. Hidden turns, echo-dropped turns, generated summaries, audio, voiceprints and the raw
 * JSONL are never read into chat evidence. Meetings are visited newest-first and every limit is reported.
 */
class ChatCorpusBuilder(
    private val sessions: SessionStore,
    private val notes: NotesStore,
    private val limits: ChatCorpusLimits = ChatCorpusLimits()
) {

    @Suppress("LoopWithTooManyJumpStatements") // the loop stops at the first reported bound
    fun build(snapshot: ChatScopeSnapshot): ChatCorpus {
        val active = sessions.availableForAi().associateBy { it.sessionId }
        val passages = mutableListOf<ChatPassage>()
        val omitted = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val usedIds = mutableSetOf<String>()
        var totalChars = 0
        var scanned = 0
        var truncated = false

        for ((index, meetingId) in snapshot.meetingIds.withIndex()) {
            if (scanned >= limits.maxMeetings) {
                omitted += snapshot.meetingIds.drop(index)
                truncated = true
                break
            }
            val candidates = activeCandidates(active[meetingId])
            if (candidates == null) {
                missing += meetingId
                continue
            }
            var completeMeeting = true
            for (candidate in candidates.passages) {
                val length = candidate.searchText.length
                if (passages.size >= limits.maxPassages || totalChars + length > limits.maxTotalChars) {
                    truncated = true
                    completeMeeting = false
                    break
                }
                if (usedIds.add(candidate.citation.citationId)) {
                    passages += candidate
                    totalChars += length
                }
            }
            if (!completeMeeting) {
                omitted += snapshot.meetingIds.drop(index)
                break
            }
            if (candidates.truncated) truncated = true
            scanned++
        }

        return ChatCorpus(
            passages = passages,
            coverage = ChatCorpusCoverage(
                requestedMeetingCount = snapshot.meetingIds.size,
                scannedMeetingCount = scanned,
                indexedPassageCount = passages.size,
                truncated = truncated,
                omittedMeetingIds = omitted.distinct(),
                missingMeetingIds = missing.distinct()
            ),
            revision = ChatDigest.revision(
                "chat-corpus-v1",
                snapshot.revision,
                passages.joinToString("\u001F") { it.citation.citationId + "|" + it.citation.sourceHash }
            )
        )
    }

    private data class Candidates(val passages: List<ChatPassage>, val truncated: Boolean)

    // The initial list is a snapshot, not permission to read a later archive or deletion.
    private fun activeCandidates(summary: SessionSummary?): Candidates? = synchronized(sessions) {
        if (summary != null && sessions.isActive(summary)) candidates(summary.sessionId, summary.title) else null
    }

    private fun candidates(meetingId: String, title: String): Candidates {
        val transcript = sessions.transcript(meetingId)
            .filter { it.droppedReason == null && it.displayText.isNotBlank() }
            .map { passage(meetingId, title, it) }
        val noteText = notes.read(meetingId).myNotes
        val allNotes = ChatNoteText.passages(noteText, limits.maxPassageChars)
        val notePassages = allNotes.take(limits.maxNotesPassagesPerMeeting)
            .map { notePassage(meetingId, title, noteText, it) }
        return Candidates(
            passages = transcript + notePassages,
            truncated = allNotes.size > limits.maxNotesPassagesPerMeeting
        )
    }

    private fun passage(meetingId: String, title: String, utterance: Utterance): ChatPassage =
        ChatPassage(
            citation = ChatCitation.Transcript(
                citationId = "t:$meetingId:${ChatDigest.sha256(utterance.id).take(12)}",
                meetingId = meetingId,
                meetingTitle = title,
                excerpt = ChatNoteText.cap(utterance.displayText, limits.maxPassageChars),
                sourceHash = transcriptHash(utterance),
                utteranceId = utterance.id,
                timestampMs = utterance.startMs,
                speaker = utterance.speaker.display
            ),
            searchText = listOf(title, utterance.speaker.display, utterance.displayText).joinToString(" "),
            context = speechContext(utterance)
        )

    private fun notePassage(
        meetingId: String,
        title: String,
        allNotes: String,
        excerpt: String
    ): ChatPassage = ChatPassage(
        citation = ChatCitation.ReaderNote(
            citationId = "n:$meetingId:${ChatDigest.sha256(excerpt).take(12)}",
            meetingId = meetingId,
            meetingTitle = title,
            excerpt = excerpt,
            sourceHash = ChatDigest.sha256(allNotes)
        ),
        searchText = listOf(title, "reader notes", excerpt).joinToString(" ")
    )
}

/** Deterministic note windows, shared by the corpus builder so a saved note citation stays reproducible. */
internal object ChatNoteText {

    fun passages(text: String, maxChars: Int): List<String> {
        val normalized = text.trim()
        if (normalized.isEmpty()) return emptyList()
        return normalized.split(Regex("\\n\\s*\\n"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .flatMap { split(it, maxChars) }
    }

    fun cap(text: String, maxChars: Int): String {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed
        val window = trimmed.take(maxChars)
        val boundary = window.lastIndexOf(' ')
        return (if (boundary > maxChars / 2) window.take(boundary) else window).trimEnd()
    }

    private fun split(text: String, maxChars: Int): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val result = mutableListOf<String>()
        var rest = text
        while (rest.length > maxChars) {
            val window = rest.take(maxChars)
            val boundary = window.lastIndexOf(' ')
            val cut = if (boundary > maxChars / 2) boundary else maxChars
            result += rest.take(cut).trim()
            rest = rest.drop(cut).trimStart()
        }
        if (rest.isNotEmpty()) result += rest
        return result
    }
}
