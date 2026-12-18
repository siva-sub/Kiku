package com.kiku.pipeline.chat

import com.kiku.core.Utterance
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationResolution
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionStore

/**
 * Rechecks saved citations against the current meeting projection (ADR-0028/0029).
 *
 * A transcript id is resolved through both the visible and the include-hidden projection, so hidden text can be
 * distinguished from a deleted meeting without ever returning the hidden text. A reader-note citation compares
 * the digest of the whole My notes section; any edit marks it changed, and a blank section marks it unavailable.
 * Generated summaries are not citation sources.
 */
class ChatCitationResolver(
    private val sessions: SessionStore,
    private val notes: NotesStore
) {

    fun resolve(citations: List<ChatCitation>): List<ChatCitationResolution> {
        if (citations.isEmpty()) return emptyList()
        val active = sessions.availableForAi().associateBy { it.sessionId }
        val results = mutableMapOf<ChatCitation, ChatCitationResolution>()
        for ((id, sources) in citations.groupBy { it.meetingId }) {
            // Serialize each read with archive/trash without locking the store across the entire library.
            synchronized(sessions) {
                val summary = active[id]
                val available = summary != null && sessions.isActive(summary)
                val transcript by lazy { transcriptState(id) }
                val noteText by lazy { notes.read(id).myNotes }
                for (source in sources) {
                    results[source] = if (!available) unavailable(source) else when (source) {
                        is ChatCitation.Transcript -> resolveTranscript(source, transcript)
                        is ChatCitation.ReaderNote -> resolveNote(source, noteText)
                    }
                }
            }
        }
        return citations.map { results.getValue(it) }
    }

    fun resolve(citation: ChatCitation): ChatCitationResolution = resolve(listOf(citation)).single()

    private data class TranscriptState(val visible: List<Utterance>, val includingHidden: List<Utterance>)

    private fun transcriptState(meetingId: String): TranscriptState = TranscriptState(
        visible = sessions.transcript(meetingId),
        includingHidden = sessions.transcript(meetingId, includeHidden = true)
    )

    private fun resolveTranscript(
        citation: ChatCitation.Transcript,
        state: TranscriptState
    ): ChatCitationResolution {
        val any = state.includingHidden.firstOrNull { it.id == citation.utteranceId }
            ?: return unavailable(citation)
        if (any.hiddenByUser) return hidden(citation)
        val current = state.visible.firstOrNull { it.id == citation.utteranceId } ?: return hidden(citation)
        val currentExcerpt = ChatNoteText.cap(current.displayText, MAX_EXCERPT)
        return if (transcriptHash(current) == citation.sourceHash) {
            ChatCitationResolution(
                citation = citation,
                status = ChatCitationStatus.AVAILABLE,
                currentExcerpt = currentExcerpt,
                currentTimestampMs = current.startMs
            )
        } else {
            ChatCitationResolution(
                citation = citation,
                status = ChatCitationStatus.CHANGED,
                currentExcerpt = currentExcerpt,
                currentTimestampMs = current.startMs
            )
        }
    }

    private fun resolveNote(
        citation: ChatCitation.ReaderNote,
        currentNotes: String
    ): ChatCitationResolution {
        if (currentNotes.isBlank()) return unavailable(citation)
        return if (ChatDigest.sha256(currentNotes) == citation.sourceHash) {
            ChatCitationResolution(
                citation = citation,
                status = ChatCitationStatus.AVAILABLE,
                currentExcerpt = citation.excerpt,
                currentTimestampMs = null
            )
        } else {
            ChatCitationResolution(citation = citation, status = ChatCitationStatus.CHANGED)
        }
    }

    private fun hidden(citation: ChatCitation): ChatCitationResolution =
        ChatCitationResolution(citation, ChatCitationStatus.HIDDEN)

    private fun unavailable(citation: ChatCitation): ChatCitationResolution =
        ChatCitationResolution(citation, ChatCitationStatus.UNAVAILABLE)

    companion object {
        /** A resolved excerpt is a preview, never the whole transcript line. */
        private const val MAX_EXCERPT = 600
    }
}
