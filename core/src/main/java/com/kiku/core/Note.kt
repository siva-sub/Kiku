package com.kiku.core

/**
 * A link from a generated note line back to the sentence it came from (ADR-0027).
 *
 * Utterance ids are stable; character offsets are not (speaker renames, cleanup edits). Storing the id is what
 * lets a note be verified six months later, and what lets a renamed speaker render correctly without rewriting
 * the file.
 */
data class Citation(val utteranceId: String, val atMs: Long)

enum class BulletKind {
    FACT,
    DECISION,
    ACTION,
    QUESTION,

    /** Written from context without a citation. Always visibly marked; never presented as fact. */
    INFERRED
}

/**
 * One line of generated notes.
 *
 * [citations] may be empty **only** when [kind] is [BulletKind.INFERRED]; the UI renders that with a dotted edge
 * and an "inferred" chip. [edited] records that the reader changed the line, so regeneration can preserve it
 * instead of silently reverting their words.
 */
data class NoteBullet(
    val text: String,
    val citations: List<Citation>,
    val kind: BulletKind,
    val edited: Boolean = false,
    /** Set when the bullet is an action item assigned to someone (ADR-0026 makes `You` assignable). */
    val assignee: SpeakerId? = null
) {
    init {
        require(kind == BulletKind.INFERRED || citations.isNotEmpty()) {
            "a $kind bullet must cite at least one utterance"
        }
    }
}

/** One generation run. Kept so a regenerate is comparable rather than feared (ADR-0027). */
data class NoteVersion(
    val templateId: String,
    val generatedAtMs: Long,
    /** The ADR-0010 rung that produced it: `mlkit`, `local:<deliverableId>`, or `transcript-only`. */
    val engine: String,
    val bullets: List<NoteBullet>,
    val afterMyNotesEdit: Boolean = false,
    /** Action metadata is version-owned; restoring/editing a bullet must not lose its owner or due date. */
    val actionItems: List<ActionItem> = emptyList(),
    /** Digest of the exact transcript and participant names this version was generated from. */
    val transcriptRevision: String? = null
)

/** Where a meeting title came from, shown in the "auto" chip so a surprise title is explicable (ADR-0016). */
enum class TitleSource { USER, CALENDAR, TOPIC, PARTICIPANTS, FALLBACK }

/**
 * A derived title plus the alternatives that were rejected, so the UI can explain itself in one tap instead of
 * guessing why the meeting is called "Meeting".
 */
data class DerivedTitle(
    val text: String,
    val source: TitleSource,
    val rejected: List<DerivedTitle> = emptyList()
) {
    init {
        require(text.isNotBlank()) { "a title is never blank; use the FALLBACK source instead" }
    }
}
