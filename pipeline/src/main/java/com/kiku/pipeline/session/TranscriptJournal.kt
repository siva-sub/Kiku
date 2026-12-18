package com.kiku.pipeline.session

import com.kiku.core.Utterance
import java.security.MessageDigest
import java.util.Base64

/** Publishing seeds one new branch. Restoring selects an existing branch without copying its turns. */
internal data class TranscriptActivation(
    override val sessionId: String,
    override val atMs: Long,
    val previous: String?,
    val versionId: String,
    val model: String? = null,
    val lines: List<Utterance> = emptyList(),
    val imported: List<Utterance> = emptyList()
) : SessionEvent {
    override val type: String get() = TYPE
    override fun fields() = mapOf(
        "session" to sessionId, "at" to atMs, "previous" to previous, "version" to versionId,
        "model" to model, "lines" to lines.map(::encode), "imported" to imported.map(::encode)
    )

    companion object {
        const val TYPE = "transcript_v1"
        const val HEAD = "x_kiku_transcript_head"

        private fun encode(line: Utterance) = Json.encodeFlat(SessionEvent.Heard(line).withKind())

        fun from(sessionId: String, atMs: Long, raw: Map<String, String?>): TranscriptActivation {
            fun turns(field: String): List<Utterance> = Json.list(raw[field]).map { encoded ->
                // Only a Heard is legal here. Do not recursively parse nested activations.
                val fields = requireNotNull(Json.decodeFlat(encoded))
                require(fields["type"] == SessionEvent.Heard.TYPE && fields["session"] == sessionId)
                val at = requireNotNull(fields["at"]?.toLongOrNull())
                requireNotNull(SessionEvent.heard(sessionId, at, fields)).utterance
            }
            return TranscriptActivation(sessionId, atMs, raw["previous"], requireNotNull(raw["version"]),
                raw["model"], turns("lines"), turns("imported"))
        }
    }
}

/**
 * A switch commits when its head and rendered transcript replace the markdown in one atomic move.
 * The head covers all preceding JSONL, including raw clocks and edits. Each switch names the preceding
 * committed head so a crash after append cannot select a prepared branch or swallow subsequent edits.
 */
internal class TranscriptJournal(private val sessionId: String) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val records = mutableListOf<SessionEvent>()
    private val switches = mutableMapOf<Int, String>()

    fun read(
        store: SessionStore,
        strict: Boolean = false,
        metadata: Map<String, String>? = null
    ): List<SessionEvent> {
        val file = store.jsonl(sessionId)
        if (file.exists()) file.forEachLine { line ->
            if (line.isNotBlank()) {
                digest.update(line.toByteArray())
                digest.update(10)
                val event = runCatching { SessionEvent.from(line) }.getOrNull()
                    ?.takeIf { it.sessionId == sessionId }
                if (strict) checkNotNull(event) { "Invalid meeting journal" }
                if (event is TranscriptActivation) switches[records.size] = fingerprint()
                if (event != null) records += event
            }
        }
        if (metadata == null && switches.isEmpty()) return records
        val fields = metadata ?: store.fileFor(sessionId)?.let { MeetingFile.parse(it.readText()).frontmatter }
        return committed(fields?.get(TranscriptActivation.HEAD))
    }

    fun nextHead(event: TranscriptActivation): String {
        val line = Json.encodeFlat(event.withKind())
        require(SessionEvent.from(line) == event) { "Transcript data cannot be stored losslessly" }
        digest.update(line.toByteArray())
        digest.update(10)
        return fingerprint()
    }

    private fun fingerprint(): String {
        val bytes = digest.digest()
        digest.update(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun committed(head: String?): List<SessionEvent> {
        var expected = head
        val accepted = mutableSetOf<Int>()
        for (index in switches.keys.toList().asReversed()) {
            if (switches[index] == expected) {
                val event = records[index] as TranscriptActivation
                check(event.sessionId == sessionId) { "Transcript belongs to another meeting" }
                accepted += index
                expected = event.previous
            }
        }
        check(expected == null) { "Transcript history is missing or damaged" }
        return records.filterIndexed { index, event -> event !is TranscriptActivation || index in accepted }
    }
}
