package com.kiku.pipeline.session

import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerLabel
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Serializes version changes with recording, reader corrections, notes, rename, and trash. */
class TranscriptHistory(private val store: SessionStore) {
    /** Creation order, including the original. Each preview reflects only its currently visible turns. */
    fun list(sessionId: String): List<TranscriptVersion> = synchronized(store) {
        val state = load(sessionId, strict = false) ?: return@synchronized emptyList()
        val meta = state.meta
        val timeline = state.timeline
        timeline.branches.map { (id, branch) ->
            val current = id == timeline.current
            val lines = if (current) state.lines else {
                MeetingProjector.build(sessionId, timeline, includeHidden = false, id).utterances
            }
            val visible = lines.filter { !it.hiddenByUser && it.droppedReason == null }
            val preview = visible.firstOrNull()?.displayText.orEmpty().replace(Regex("\\s+"), " ").trim().take(120)
            TranscriptVersion(id, branch.seed?.model ?: meta.finalModelId ?: meta.liveModelId ?: "Original",
                branch.seed?.atMs ?: meta.startedAtMs, visible.size, preview, current)
        }
    }

    /** Publish fresh recognition only if the complete visible input to that run is still current. */
    fun publish(sessionId: String, model: String, lines: List<Utterance>, expected: List<Utterance>) {
        synchronized(store) {
            check(store.isActive(sessionId)) { "Recognition requires an active meeting" }
            val state = checkNotNull(load(sessionId)) { "Meeting no longer exists" }
            check(expected == state.lines.filterNot { it.hiddenByUser }) { "Transcript changed during recognition" }
            require(model.isNotBlank() && lines.isNotEmpty()) { "No transcription result" }
            val manual = state.lines.filter { it.source == UtteranceSource.MANUAL }
            val batch = lines + manual
            require(batch.distinctBy { it.id }.size == batch.size) { "Duplicate transcript turn" }
            for (line in lines) {
                require(line.sessionId == sessionId && line.id.isNotBlank()) { "Invalid meeting turn" }
                require(line.startMs >= 0 && line.endMs > line.startMs) { "Invalid transcript timing" }
                require(line.displayText.isNotBlank() && !line.hiddenByUser && line.droppedReason == null)
                val local = line.speaker as? SpeakerLabel.LocalParticipant
                require(local == null || local.participant in state.projection.participants) { "Unknown participant" }
            }
            val imported = if (state.projection.hasTranscriptData) emptyList() else state.lines
            commit(state, TranscriptActivation(sessionId, System.currentTimeMillis(), state.head,
                UUID.randomUUID().toString(), model, batch, imported))
        }
    }

    /** Capture under lock, then release the meeting for the entire model run. Preview never writes. */
    suspend fun previewCleanup(
        sessionId: String,
        request: CleanupRequest,
        progress: (Int, Int) -> Unit = { _, _ -> },
        clean: suspend (String, List<String>) -> String
    ): CleanupPreview {
        val (head, lines) = synchronized(store) {
            check(store.isActive(sessionId)) { "Cleanup requires a finished meeting" }
            val state = checkNotNull(load(sessionId))
            state.head to state.lines
        }
        return proposeCleanup(sessionId, head, lines, request, progress, clean)
    }

    /** Re-read every turn and the version head before a single atomic journal switch (ADR-0028). */
    fun acceptCleanup(preview: CleanupPreview, approved: Set<String>) {
        synchronized(store) {
            val id = preview.sessionId
            check(store.isActive(id)) { "Cleanup requires a finished meeting" }
            val state = checkNotNull(load(id))
            check(state.head == preview.head && state.lines == preview.expected) { "Transcript changed" }
            val lines = preview.applyTo(state.lines, approved)
            val imported = if (state.projection.hasTranscriptData) emptyList() else state.lines
            commit(state, TranscriptActivation(id, System.currentTimeMillis(), state.head,
                UUID.randomUUID().toString(), "${preview.pass.label} · cleanup", lines, imported))
        }
    }

    /** A restore is a selection, not a rewind. Every branch retains all of its newer corrections. */
    fun restore(sessionId: String, versionId: String) {
        synchronized(store) {
            val state = checkNotNull(load(sessionId)) { "Meeting no longer exists" }
            require(versionId in state.timeline.branches) { "Unknown transcript version" }
            if (versionId == state.timeline.current) return
            commit(state, TranscriptActivation(sessionId, System.currentTimeMillis(), state.head, versionId))
        }
    }

    private class State(
        val meta: SessionMeta,
        val content: String,
        val head: String?,
        val journal: TranscriptJournal,
        val events: List<SessionEvent>,
        val timeline: TranscriptTimeline,
        val projection: MeetingProjection,
        val lines: List<Utterance>
    )

    private fun load(id: String, strict: Boolean = true): State? {
        if (store.isTrashed(id)) return null
        val trail = store.jsonl(id)
        check(!Files.isSymbolicLink(store.sessionsDirectory.toPath()) && !Files.isSymbolicLink(trail.toPath()))
        val meeting = store.fileFor(id) ?: return null
        val temp = File(meeting.parentFile, ".${meeting.name}.tmp")
        check(!Files.isSymbolicLink(meeting.toPath()) && !Files.isSymbolicLink(temp.toPath()))
        val content = meeting.readText()
        val fields = MeetingFile.parse(content).frontmatter
        if (fields["x_kiku_session_id"] != id) return null
        val journal = TranscriptJournal(id)
        val events = journal.read(store, strict, fields)
        val timeline = TranscriptTimeline(id, events)
        val projection = MeetingProjector.build(id, timeline, includeHidden = true)
        val lines = if (projection.hasTranscriptData) projection.utterances else store.transcript(id)
        return State(checkNotNull(store.metadata(id)), content, fields[TranscriptActivation.HEAD],
            journal, events, timeline, projection, lines)
    }

    private fun commit(state: State, change: TranscriptActivation) {
        val projection = MeetingProjector.build(change.sessionId, state.events + change, includeHidden = false)
        val head = state.journal.nextHead(change)
        val updated = render(state.content, projection, head)
        check(store.append(change)) { "Could not save the transcript" }
        checkNotNull(store.updateContent(change.sessionId) { updated }) { "Could not select the transcript" }
    }

    /** Patch only version-owned fields: the latest reader text, title, notes, and unknown metadata survive. */
    private fun render(content: String, projection: MeetingProjection, head: String): String {
        val old = MeetingFile.parse(content)
        val turns = MeetingProjector.notesTranscript(projection)
        val previousSpeakers = old.transcript.mapTo(hashSetOf()) { it.speaker }
        val retained = old.participants.filterNot { it in previousSpeakers }
        val owners = old.sections["Action Items"]?.let(MeetingFile::actionOwners).orEmpty()
        val roster = (retained + owners + projection.participants.map { it.displayName } +
            turns.map { it.speaker.display }).map(MeetingFile::sanitisedName).distinct()
        val lines = MeetingPatch.metadata(content, mapOf(TranscriptActivation.HEAD to head)).lines().toMutableList()
        val header = lines.indexOfFirst { it == "---" } + 1
        val fields = (header until lines.size).takeWhile { lines[it] != "---" }
        fields.firstOrNull { lines[it].startsWith("participants:") }?.let { index ->
            lines[index] = "participants: " + roster.joinToString(", ", "[", "]", transform = MeetingYaml::quote)
        }
        val start = lines.indexOfFirst { it == "## Transcript" }
        check(start >= 0) { "Missing transcript section" }
        val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("## ") } ?: lines.size
        val body = turns.joinToString("\n\n", transform = MeetingFile::renderUtterance)
        val text = (lines.take(start + 1) + listOf("", body, "") + lines.drop(end)).joinToString("\n")
        val version = NoteStateCodec.decode(old.frontmatter["x_kiku_note_versions"]).current
        return NotesReview.sync(text, NotesReview.isStale(version, projection))
    }
}
