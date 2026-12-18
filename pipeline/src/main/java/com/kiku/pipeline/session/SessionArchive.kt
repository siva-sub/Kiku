package com.kiku.pipeline.session

import com.kiku.core.SessionPhase
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

private val sessionIdPattern = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,180}")

private fun validId(id: String) = sessionIdPattern.matches(id) && ".." !in id

internal fun validateId(id: String) {
    require(validId(id)) { "invalid session id" }
}

internal fun File.isMeetingFile(): Boolean = name.endsWith(".md") && Files.isRegularFile(toPath(), NOFOLLOW_LINKS)

internal fun File.parsedMeeting(): MeetingFile.Parsed? = runCatching { MeetingFile.parse(readText()) }.getOrNull()

internal fun MeetingFile.Parsed.sessionId(file: File): String =
    frontmatter["x_kiku_session_id"] ?: file.nameWithoutExtension

internal fun SessionStore.eligibleFile(file: File, id: String): Boolean {
    val parsed = file.parsedMeeting() ?: return false
    return parsed.sessionId(file) == id && !unfinished(id, parsed)
}

private val settled = setOf(SessionPhase.IDLE.name, SessionPhase.DONE.name)

/** A crash can leave a completed markdown file but no final journal transition, or the reverse. */
internal fun SessionStore.unfinished(id: String, parsed: MeetingFile.Parsed): Boolean {
    val phase = parsed.frontmatter["x_kiku_phase"]
    if (phase != null && phase !in settled) return true
    val journal = jsonl(id)
    if (Files.notExists(journal.toPath(), NOFOLLOW_LINKS)) return false
    if (!Files.isRegularFile(journal.toPath(), NOFOLLOW_LINKS)) return true
    // Library scans need the last phase, not all transcript revisions or a materialized event history.
    return runCatching {
        val last = journal.useLines { lines ->
            lines.filter { SessionEvent.Phase.TYPE in it }.mapNotNull(Json::decodeFlat)
                .lastOrNull { it["type"] == SessionEvent.Phase.TYPE && it["session"] == id }
        }
        last != null && last["phase"] !in settled
    }.getOrDefault(true)
}

/** An empty, session-keyed marker: renames and edits cannot undo privacy or export it into the markdown. */
internal fun SessionStore.archiveMarker(sessionId: String): File {
    validateId(sessionId)
    return File(sessionsDirectory, "$sessionId.archived")
}

/** An archived transcript may be edited or switched to a stored version, never replaced by late recognition. */
internal fun SessionEvent.readerEdit(): Boolean = this is MeetingEditEvent || this is SessionEvent.Named ||
    this is TranscriptActivation && model == null

/** Only a definitely absent marker permits general retrieval. */
internal fun SessionStore.hasArchiveMarker(sessionId: String): Boolean =
    !Files.notExists(archiveMarker(sessionId).toPath(), NOFOLLOW_LINKS)

internal fun SessionStore.listed(sessionId: String, archived: Boolean): Boolean {
    if (!validId(sessionId) || isTrashed(sessionId)) return false
    return archived == hasArchiveMarker(sessionId)
}

internal fun SessionStore.setArchived(sessionId: String, archived: Boolean): Boolean {
    if (Files.isSymbolicLink(sessionsDirectory.toPath()) || readerFile(sessionId) == null) return false
    val marker = archiveMarker(sessionId)
    val path = marker.toPath()
    if (Files.isRegularFile(path, NOFOLLOW_LINKS)) return archived || marker.delete()
    if (!Files.notExists(path, NOFOLLOW_LINKS)) return false
    return !archived || marker.createNewFile()
}
