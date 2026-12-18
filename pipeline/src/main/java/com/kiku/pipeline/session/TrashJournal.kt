package com.kiku.pipeline.session

import com.kiku.core.TrashedMeeting
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class TrashState { MOVING, COMPLETE, RESTORING }

/**
 * The journal that makes a multi-artefact move recoverable. It is written before the first artefact moves and
 * lives beside them, so a process death leaves either a meeting that is still live or a trash directory whose
 * remaining artefacts can be found by id.
 */
internal data class TrashRecord(
    val sessionId: String,
    val title: String,
    val startedAtMs: Long,
    val trashedAtMs: Long,
    val utteranceCount: Int,
    val participants: List<String>,
    val meetingFile: String,
    val state: TrashState,
    val restoreFile: String? = null
) {
    init {
        require(sessionId.isNotBlank() && meetingFile.isNotBlank()) { "trash records name their meeting" }
        require('/' !in meetingFile && '\\' !in meetingFile && ".." !in meetingFile) {
            "a trash record holds a plain meeting filename"
        }
    }

    fun listed(): TrashedMeeting = TrashedMeeting(
        sessionId = sessionId,
        title = title,
        startedAtMs = startedAtMs,
        trashedAtMs = trashedAtMs,
        utteranceCount = utteranceCount,
        participants = participants
    )
}

internal object TrashJournal {
    const val FILE = ".trash-journal"

    fun write(dir: File, record: TrashRecord): Boolean {
        val target = File(dir, FILE)
        val tmp = File(dir, ".$FILE.tmp")
        val written = runCatching {
            check(dir.isDirectory || dir.mkdirs()) { "trash directory is unavailable" }
            FileOutputStream(tmp).use { out ->
                out.write(Json.encodeFlat(fields(record)).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false)
        if (!written) tmp.delete()
        return written
    }

    fun read(dir: File): TrashRecord? {
        val file = File(dir, FILE)
        if (!file.isFile) return null
        return runCatching {
            val raw = requireNotNull(Json.decodeFlat(file.readText()))
            val sessionId = requireNotNull(raw["session"])
            val meetingFile = plainName(requireNotNull(raw["meeting"]))
            TrashRecord(
                sessionId = sessionId,
                title = raw["title"] ?: "Meeting",
                startedAtMs = requireNotNull(raw["started"]).toLong(),
                trashedAtMs = requireNotNull(raw["trashed"]).toLong(),
                utteranceCount = raw["count"]?.toIntOrNull() ?: 0,
                participants = Json.list(raw["participants"]),
                meetingFile = meetingFile,
                state = TrashState.valueOf(requireNotNull(raw["state"])),
                restoreFile = raw["restore"]?.let(::plainName)
            )
        }.getOrNull()
    }

    private fun fields(record: TrashRecord): Map<String, Any?> = mapOf(
        "session" to record.sessionId,
        "title" to record.title,
        "started" to record.startedAtMs,
        "trashed" to record.trashedAtMs,
        "count" to record.utteranceCount,
        "participants" to record.participants,
        "meeting" to record.meetingFile,
        "state" to record.state.name,
        "restore" to record.restoreFile
    )

    private fun plainName(name: String): String {
        val plain = name.substringAfterLast('/').substringAfterLast('\\')
        require(plain.isNotBlank() && plain != "." && plain != ".." && ".." !in plain) {
            "trash filenames cannot escape their directory"
        }
        return plain
    }
}
