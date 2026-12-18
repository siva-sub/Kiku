package com.kiku.pipeline.session

import com.kiku.core.TrashedMeeting
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A pending journal is private even if the meeting itself has not moved yet. */
internal fun SessionStore.isTrashed(sessionId: String): Boolean {
    validateId(sessionId)
    val dir = File(File(rootDirectory, SessionStore.TRASH_DIR), sessionId)
    if (!dir.isDirectory) return false
    val ignoredTemp = ".${TrashJournal.FILE}.tmp"
    return dir.listFiles()?.any { it.name != ignoredTemp } ?: true
}

/**
 * A move takes the meeting file, JSONL trail, retained audio and optional archive marker into
 * a private trash directory as one journalled operation; permanent deletion is only ever able to see that
 * directory, so speaker profiles, voiceprints and other meetings are unreachable by construction
 * (ADR-0028).
 */
class SessionTrash(private val store: SessionStore) {
    private val trashRoot: File get() = File(store.rootDirectory, SessionStore.TRASH_DIR)

    fun move(sessionId: String, atMs: Long = System.currentTimeMillis()): Boolean = synchronized(store) {
        validateId(sessionId)
        if (atMs < 0 || !trashIsConfined()) return@synchronized false
        recover()
        val target = File(trashRoot, sessionId)
        if (target.exists() && !isDirectChild(target)) return@synchronized false
        val journal = TrashJournal.read(target)
        val live = store.fileFor(sessionId)
        when {
            live == null -> journal?.sessionId == sessionId
            journal != null -> false
            target.exists() && !onlyJournalTemp(target) -> false
            else -> {
                target.deleteRecursively()
                beginMove(sessionId, atMs, live, target)
            }
        }
    }

    private fun beginMove(sessionId: String, atMs: Long, live: File, target: File): Boolean {
        val marker = store.archiveMarker(sessionId)
        if (Files.isSymbolicLink(marker.toPath()) || marker.isDirectory) return false
        val meta = store.metadata(sessionId) ?: return false
        val lines = store.transcript(sessionId, includeHidden = true)
        val roster = MeetingProjector.build(sessionId, store.events(sessionId), includeHidden = true)
        val parsedTitle = runCatching { MeetingFile.parse(live.readText()).title }.getOrNull()
        val record = TrashRecord(
            sessionId = sessionId,
            title = meta.title?.text ?: parsedTitle ?: "Meeting",
            startedAtMs = meta.startedAtMs,
            trashedAtMs = atMs,
            utteranceCount = lines.count { it.droppedReason == null },
            participants = (roster.participants.map { it.displayName } + lines.map { it.speaker.display })
                .distinct().ifEmpty { meta.participants },
            meetingFile = live.name,
            state = TrashState.MOVING
        )
        if (!target.isDirectory && !target.mkdirs()) return false
        if (!TrashJournal.write(target, record)) {
            target.deleteRecursively()
            return false
        }
        return finishMove(target, record)
    }

    fun list(): List<TrashedMeeting> = synchronized(store) {
        if (!trashIsConfined()) return@synchronized emptyList()
        recover()
        trashRoot.listFiles { file -> file.isDirectory }
            .orEmpty()
            .filter(::isDirectChild)
            .mapNotNull { dir -> TrashJournal.read(dir)?.listed() }
            .sortedByDescending { it.trashedAtMs }
    }

    fun restore(sessionId: String): Boolean = synchronized(store) {
        validateId(sessionId)
        if (!trashIsConfined()) return@synchronized false
        recover()
        val dir = File(trashRoot, sessionId)
        if (dir.exists() && !isDirectChild(dir)) return@synchronized false
        val record = TrashJournal.read(dir) ?: return@synchronized (store.fileFor(sessionId) != null)
        if (liveCollision(sessionId)) return@synchronized false
        val name = uniqueMeetingName(record.restoreFile ?: record.meetingFile)
        val restoring = record.copy(state = TrashState.RESTORING, restoreFile = name)
        if (!TrashJournal.write(dir, restoring)) return@synchronized false
        finishRestore(dir, restoring)
    }

    fun deletePermanently(sessionId: String): Boolean = synchronized(store) {
        validateId(sessionId)
        if (!trashIsConfined()) return@synchronized false
        recover()
        val dir = File(trashRoot, sessionId)
        if (!dir.exists() || !isDirectChild(dir)) return@synchronized false
        if (TrashJournal.read(dir) == null) return@synchronized false
        if (liveCollision(sessionId)) return@synchronized false
        dir.deleteRecursively()
    }

    private fun finishMove(dir: File, record: TrashRecord): Boolean {
        if (!isDirectChild(dir)) return false
        val liveMeeting = store.fileFor(record.sessionId)
        val meetingInTrash = File(dir, record.meetingFile)
        if (meetingInTrash.exists()) {
            if (liveMeeting != null) return false
        } else {
            if (liveMeeting == null || !moveArtifact(liveMeeting, meetingInTrash)) return false
        }
        return settleMove(store.jsonl(record.sessionId), File(dir, JSONL)) &&
            settleMove(store.audioDirectory(record.sessionId), File(dir, AUDIO)) &&
            settleMove(store.archiveMarker(record.sessionId), File(dir, ARCHIVED)) &&
            TrashJournal.write(dir, record.copy(state = TrashState.COMPLETE))
    }

    private fun finishRestore(dir: File, record: TrashRecord): Boolean {
        if (!isDirectChild(dir)) return false
        val name = record.restoreFile ?: record.meetingFile
        val meetingInTrash = File(dir, record.meetingFile)
        val meetingLive = File(store.sessionsDirectory, name)
        if (meetingInTrash.exists()) {
            if (meetingLive.exists() || !moveArtifact(meetingInTrash, meetingLive)) return false
        } else if (!meetingLive.exists()) {
            return false
        }
        return settleRestore(File(dir, JSONL), store.jsonl(record.sessionId)) &&
            settleRestore(File(dir, AUDIO), store.audioDirectory(record.sessionId)) &&
            settleRestore(File(dir, ARCHIVED), store.archiveMarker(record.sessionId)) &&
            dir.deleteRecursively()
    }

    private fun settleMove(live: File, trashed: File): Boolean {
        if (trashed.exists()) return !live.exists()
        if (!live.exists()) return true
        return moveArtifact(live, trashed)
    }

    private fun settleRestore(trashed: File, live: File): Boolean {
        if (!trashed.exists()) return true
        if (live.exists()) return false
        return moveArtifact(trashed, live)
    }

    private fun moveArtifact(from: File, to: File): Boolean {
        if (!from.exists() || to.exists()) return false
        val parent = to.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
        return runCatching {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            true
        }.getOrElse {
            val copied = runCatching { from.copyRecursively(to, overwrite = false) }.getOrDefault(false)
            if (copied && from.deleteRecursively()) true else {
                to.deleteRecursively()
                false
            }
        }
    }

    private fun recover() {
        if (!trashIsConfined()) return
        trashRoot.listFiles { file -> file.isDirectory }.orEmpty()
            .filter(::isDirectChild)
            .forEach { dir ->
                val record = TrashJournal.read(dir) ?: return@forEach
                runCatching {
                    when (record.state) {
                        TrashState.MOVING -> finishMove(dir, record)
                        TrashState.RESTORING -> finishRestore(dir, record)
                        TrashState.COMPLETE -> Unit
                    }
                }
            }
    }

    private fun onlyJournalTemp(dir: File): Boolean = dir.listFiles().orEmpty()
        .all { it.name == ".${TrashJournal.FILE}.tmp" }

    private fun liveCollision(sessionId: String): Boolean =
        store.fileFor(sessionId) != null ||
            store.archiveMarker(sessionId).exists() ||
            store.jsonl(sessionId).exists() ||
            store.audioDirectory(sessionId).exists()

    private fun uniqueMeetingName(original: String): String {
        if (!File(store.sessionsDirectory, original).exists()) return original
        val stem = original.removeSuffix(".md")
        var suffix = 2
        while (File(store.sessionsDirectory, "$stem-$suffix.md").exists()) suffix++
        return "$stem-$suffix.md"
    }

    private fun trashIsConfined(): Boolean = runCatching {
        val root = store.rootDirectory.canonicalFile.toPath()
        val trashed = trashRoot.canonicalFile.toPath()
        trashed.startsWith(root) && trashed != root
    }.getOrDefault(false)

    private fun isDirectChild(dir: File): Boolean = runCatching {
        trashIsConfined() && dir.canonicalFile.parentFile == trashRoot.canonicalFile
    }.getOrDefault(false)

    private companion object {
        const val ARCHIVED = "archived"
        const val JSONL = "session.jsonl"
        const val AUDIO = "audio"
    }
}
