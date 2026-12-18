package com.kiku.pipeline.session

import com.kiku.core.CaptureTier
import com.kiku.core.DerivedTitle
import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TitleSource
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.pipeline.meeting.TitleDeriver
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Durable meeting files + append-only precision/audit logs. A directory listing remains the only index. */
class SessionStore(private val root: File, private val zone: ZoneId = ZoneId.systemDefault()) {
    private val sessions = File(root, DIR)

    @Synchronized
    fun append(event: SessionEvent): Boolean {
        if (isTrashed(event.sessionId) || hasArchiveMarker(event.sessionId) && !event.readerEdit()) return false
        val file = jsonl(event.sessionId)
        return runCatching {
            sessions.mkdirs()
            FileOutputStream(file, true).use { out ->
                if (event is TranscriptActivation && file.length() > 0) {
                    // An imported or recovered trail may end on a complete record without a line terminator.
                    RandomAccessFile(file, "r").use { trail ->
                        trail.seek(trail.length() - 1)
                        if (trail.read() != '\n'.code) out.write('\n'.code)
                    }
                }
                out.write((Json.encodeFlat(event.withKind()) + "\n").toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun events(sessionId: String): List<SessionEvent> = TranscriptJournal(sessionId).read(this)

    @Synchronized
    fun writeMeeting(meta: SessionMeta, title: String, notes: MeetingNotes?, transcript: List<Utterance>): File {
        check(!hasArchiveMarker(meta.id)) { "session is archived" }
        return save(meta, title, notes, transcript)
    }

    private fun save(meta: SessionMeta, title: String, notes: MeetingNotes?, transcript: List<Utterance>): File {
        check(!isTrashed(meta.id)) { "session is in trash" }
        val existing = fileFor(meta.id)
        val previous = existing?.let { MeetingFile.parse(it.readText()) }
        // A retry may no longer have calendar permission, or a rename may have raced the final pass.
        val keepSource = when (previous?.frontmatter?.get("x_kiku_title_source")) {
            "USER" -> TitleSource.USER
            "CALENDAR" -> TitleSource.CALENDAR.takeUnless { meta.title?.source == TitleSource.USER }
            else -> null
        }
        val effectiveTitle = if (keepSource != null) previous?.title ?: title else title
        val effectiveMeta = keepSource?.let { meta.copy(title = DerivedTitle(effectiveTitle, it)) } ?: meta
        val extensions = previous?.frontmatter.orEmpty().filterKeys {
            it.startsWith("x_") && it !in GENERATED_KEYS
        }
        val renderMeta = effectiveMeta.copy(
            participants = (effectiveMeta.participants + preservedOwners(previous, notes)).distinct()
        )
        var content = MeetingFile.render(renderMeta, effectiveTitle, notes, transcript, zone, extensions)
        content = preserveSections(content, previous, notes)
        content = withReview(content, meta.id, previous, notes != null)
        val target = unusedTarget(MeetingFile.fileName(effectiveMeta, effectiveTitle, zone), meta.id)
        writeAtomically(target, content)
        if (existing != null && existing != target) check(existing.delete()) { "old meeting name could not be removed" }
        return target
    }

    private fun preservedOwners(previous: MeetingFile.Parsed?, notes: MeetingNotes?): List<String> =
        if (notes == null) previous?.sections?.get("Action Items")
            ?.let { MeetingFile.actionOwners(it) }.orEmpty() else emptyList()

    private fun preserveSections(
        initial: String,
        previous: MeetingFile.Parsed?,
        notes: MeetingNotes?
    ): String = previous?.sections.orEmpty().entries.fold(initial) { content, (name, body) ->
        when {
            name == "Transcript" || name == NotesReview.SECTION -> content
            notes == null || name !in GENERATED_SECTIONS -> MeetingPatch.section(content, name, body)
            else -> content
        }
    }

    private fun withReview(
        content: String,
        sessionId: String,
        previous: MeetingFile.Parsed?,
        freshNotes: Boolean
    ): String {
        if (freshNotes) return NotesReview.sync(content, false)
        val version = previous?.frontmatter?.get("x_kiku_note_versions")
            ?.let { NoteStateCodec.decode(it).current }
        val projection = MeetingProjector.build(sessionId, events(sessionId), includeHidden = false)
        return NotesReview.sync(content, NotesReview.isStale(version, projection))
    }

    @Synchronized fun list(): List<SessionSummary> = summaries(includeTags = true)
    @Synchronized fun archived(): List<SessionSummary> = summaries(includeTags = true, archived = true)
    @Synchronized fun archive(sessionId: String): Boolean = setArchived(sessionId, true)
    @Synchronized fun unarchive(sessionId: String): Boolean = setArchived(sessionId, false)

    @Synchronized fun readerFile(sessionId: String): File? = if (isTrashed(sessionId)) null else fileFor(sessionId)

    /** Reader lists retain unfinished recordings for recovery; AI discovery must never include them. */
    @Synchronized fun availableForAi(): List<SessionSummary> = list().filterNot { it.unfinished }

    /** Revalidate a saved reference before using it for retrieval or inference, never for direct reader edits. */
    @Synchronized fun isActive(sessionId: String): Boolean =
        listed(sessionId, archived = false) && meetingFiles().any { eligibleFile(it, sessionId) }

    /** Recheck a listed file without searching every meeting again. A rename invalidates the old summary. */
    @Synchronized fun isActive(summary: SessionSummary): Boolean {
        val file = File(sessions, summary.fileName)
        return listed(summary.sessionId, archived = false) && file.name == summary.fileName &&
            file.isMeetingFile() && eligibleFile(file, summary.sessionId)
    }

    private fun summaries(includeTags: Boolean, archived: Boolean = false) = meetingFiles().mapNotNull { file ->
        val parsed = file.parsedMeeting() ?: return@mapNotNull null
        val sessionId = parsed.sessionId(file)
        if (!listed(sessionId, archived)) return@mapNotNull null
        SessionSummary(
            sessionId = sessionId,
            title = parsed.title ?: file.nameWithoutExtension,
            fileName = file.name,
            startedAtMs = startedAt(parsed, file),
            participants = parsed.participants,
            utteranceCount = parsed.transcript.size,
            hasNotes = GENERATED_SECTIONS.any { section ->
                parsed.sections[section]?.let { it.isNotBlank() && it != "_(not generated)_" } == true
            },
            tags = if (includeTags) parsed.displayTags() else emptyList(),
            hasMyNotes = !parsed.sections["My notes"].isNullOrBlank(),
            unfinished = unfinished(sessionId, parsed)
        )
    }.sortedByDescending { it.startedAtMs }

    fun rename(sessionId: String, newTitle: String, source: TitleSource = TitleSource.USER): File? =
        replaceMetadata(sessionId, DerivedTitle(newTitle, source), null)

    @Synchronized
    internal fun replaceMetadata(sessionId: String, title: DerivedTitle, tags: List<String>?): File? {
        val automatic = title.source != TitleSource.USER
        if (isTrashed(sessionId) || automatic && !isActive(sessionId)) return null
        val existing = fileFor(sessionId) ?: return null
        val meta = metadata(sessionId) ?: return null
        val pinned = meta.title?.source == TitleSource.USER || meta.title?.source == TitleSource.CALENDAR
        if (automatic && (pinned || meta.title?.text == title.text)) return existing
        val content = MeetingPatch.title(existing.readText(), title.text, title.source, tags)
        val target = unusedTarget(MeetingFile.fileName(meta, title.text, zone), sessionId)
        writeAtomically(target, content)
        if (target != existing) check(existing.delete()) { "old meeting name could not be removed" }
        return target
    }

    @Synchronized
    fun delete(sessionId: String): Boolean {
        if (isTrashed(sessionId)) return false
        val file = fileFor(sessionId) ?: return false
        // Remove the trail and audio before the only readable index, so a failed step leaves a meeting a reader
        // can still recover rather than orphaned audio with nothing pointing at it.
        val trail = jsonl(sessionId)
        if (trail.exists() && !trail.delete()) return false
        val audio = audioDirectory(sessionId)
        if (audio.exists() && !audio.deleteRecursively()) return false
        if (!file.delete()) return false
        val marker = archiveMarker(sessionId)
        return !marker.exists() || marker.delete()
    }

    @Synchronized
    fun fileFor(sessionId: String): File? {
        validateId(sessionId)
        return meetingFiles().firstOrNull { it.parsedMeeting()?.sessionId(it) == sessionId }
    }

    fun jsonl(sessionId: String): File { validateId(sessionId); return File(sessions, "$sessionId.jsonl") }
    fun audioDirectory(sessionId: String): File { validateId(sessionId); return File(sessions, "audio/$sessionId") }

    /** Native/final re-decodes append another Heard with the same id; latest state wins without changing citations. */
    @Synchronized
    fun transcript(sessionId: String, includeHidden: Boolean = false): List<Utterance> {
        val projection = MeetingProjector.build(sessionId, events(sessionId), includeHidden)
        if (projection.hasTranscriptData) return projection.utterances
        val file = fileFor(sessionId) ?: return emptyList()
        val parsed = MeetingFile.parse(file.readText())
        return parsed.transcript.mapIndexed { index, line ->
            Utterance("$sessionId-import-$index", sessionId,
                if (line.speaker == "You") Stream.ME else Stream.THEM,
                when (line.speaker) {
                    "You" -> SpeakerLabel.You
                    "Them" -> SpeakerLabel.Them
                    else -> SpeakerLabel.Named(SpeakerId("import-${line.speaker}"), line.speaker)
                }, line.text, startMs = line.startMs,
                endMs = parsed.transcript.getOrNull(index + 1)?.startMs ?: line.startMs + 1000,
                source = UtteranceSource.IMPORTED)
        }
    }

    /** Rebuild the human-readable meeting file from the correction projection, keeping notes and unknown sections. */
    @Synchronized
    internal fun rewriteProjection(sessionId: String, participantNames: List<String>): Boolean {
        val meta = metadata(sessionId) ?: return false
        val turns = transcript(sessionId)
        val title = TitleDeriver.afterEdit(meta.title, turns, participantNames)
        save(meta.copy(participants = participantNames, title = title), title.text, null, turns)
        return true
    }

    internal val rootDirectory: File get() = root
    internal val sessionsDirectory: File get() = sessions

    @Synchronized
    fun metadata(sessionId: String): SessionMeta? {
        val file = fileFor(sessionId) ?: return null
        val parsed = MeetingFile.parse(file.readText())
        val fields = parsed.frontmatter
        val start = startedAt(parsed, file)
        return SessionMeta(sessionId, start,
            endedAtMs = fields["x_kiku_ended_at"]?.toLongOrNull(),
            captureTier = fields["x_kiku_capture_tier"]?.let { runCatching { CaptureTier.valueOf(it) }.getOrNull() }
                ?: CaptureTier.MIC_ONLY,
            liveModelId = fields["x_kiku_live_model"], finalModelId = fields["x_kiku_final_model"],
            title = DerivedTitle(parsed.title ?: "Meeting",
                fields["x_kiku_title_source"]?.let { runCatching { TitleSource.valueOf(it) }.getOrNull() }
                    ?: TitleSource.FALLBACK),
            participants = parsed.participants,
            phase = fields["x_kiku_phase"]?.let { runCatching { SessionPhase.valueOf(it) }.getOrNull() }
                ?: SessionPhase.DONE)
    }

    @Synchronized
    fun recoverable(): List<String> = summaries(includeTags = false).filter { it.unfinished }.map { it.sessionId }

    @Synchronized
    fun updateContent(sessionId: String, transform: (String) -> String): File? {
        if (isTrashed(sessionId)) return null
        val file = fileFor(sessionId) ?: return null
        writeAtomically(file, transform(file.readText()))
        return file
    }

    private fun meetingFiles(): List<File> = sessions.listFiles { file -> file.isMeetingFile() }?.toList().orEmpty()

    private fun unusedTarget(name: String, sessionId: String): File {
        val existing = fileFor(sessionId)
        var candidate = File(sessions, name)
        var suffix = 2
        while (candidate.exists() && candidate != existing) {
            candidate = File(sessions, name.removeSuffix(".md") + "-${suffix++}.md")
        }
        return candidate
    }

    private fun writeAtomically(target: File, content: String) {
        check(sessions.isDirectory || sessions.mkdirs()) { "session storage is unavailable" }
        val tmp = File(sessions, ".${target.name}.tmp")
        FileOutputStream(tmp).use { out -> out.write(content.toByteArray(Charsets.UTF_8)); out.fd.sync() }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun startedAt(parsed: MeetingFile.Parsed, file: File): Long =
        parsed.frontmatter["date"]?.let {
            runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
        }
            ?: runCatching { LocalDateTime.parse(file.name.split('-').take(4).joinToString("-"),
                DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")).atZone(zone).toInstant().toEpochMilli() }
                .getOrDefault(file.lastModified())

    companion object {
        const val DIR = "sessions"
        internal const val TRASH_DIR = "trash"
        private val GENERATED_SECTIONS = setOf("Summary", "Action Items", "Decisions")
        private val GENERATED_KEYS = setOf("x_kiku_session_id", "x_kiku_capture_tier", "x_kiku_phase",
            "x_kiku_ended_at", "x_kiku_live_model", "x_kiku_final_model", "x_kiku_title_source", AUTO_TAGS)
    }
}
