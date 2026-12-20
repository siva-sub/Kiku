package com.kiku.app.controller

import android.net.Uri
import com.kiku.app.capture.CapturePhase
import com.kiku.app.files.ExportFormat
import com.kiku.app.files.ExportOptions
import com.kiku.app.files.ExportStatus
import com.kiku.app.files.MeetingExport
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.session.MeetingFile
import com.kiku.pipeline.session.MeetingPatch
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionSummary
import com.kiku.pipeline.session.displayTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

internal class SessionActions(private val env: AppEnvironment) {
    private val navigation = AtomicLong()
    private val readerNotes = ReaderNotesSaver(env.scope,
        write = ::persistMyNotes,
        onFailure = { failure ->
            env.update { it.copy(error = "Reader notes could not be saved: ${failure.message}") }
        })

    fun refresh() = env.work("sessions") {
        env.documents.pruneShares()
        val profiles = env.voices.all().map { it.profile }
        // Publish the three destinations together; a refresh started before a swipe must not undo it.
        synchronized(env.store) {
            val trashed = com.kiku.pipeline.session.SessionTrash(env.store).list()
            val list = refreshedSessions()
            val archived = env.store.archived()
            val recoverable = list.filter { it.unfinished }.map { it.sessionId }
            val queue = list.filterNot { it.unfinished }.sortedBy { it.startedAtMs }.map { it.sessionId }
                .filter { DeferredSpeech(env.store.audioDirectory(it)).exists }
            env.update { current ->
                current.copy(sessions = list.map { it.withMyNotes(current.draft(it.sessionId)) },
                    archivedMeetings = archived.map { it.withMyNotes(current.draft(it.sessionId)) },
                    recoverySessionIds = recoverable, profiles = profiles, trashedMeetings = trashed,
                    queuedMeetings = queue)
            }
        }
    }

    private fun refreshedSessions(): List<SessionSummary> {
        val listed = env.store.list()
        if (listed.none { it.unfinished }) return listed
        val recovered = recoverInterruptedMeetings(env.store) {
            val capture = env.capture.state.value
            RuntimeBudget.anyCaptureActive(env) || capture.sessionId != null &&
                capture.phase != CapturePhase.FINISHED && capture.phase != CapturePhase.FAILED
        }
        return if (recovered.isEmpty()) listed else env.store.list()
    }

    fun open(id: String): Job = open(id, activeOnly = false)
    fun openActive(id: String): Job = open(id, activeOnly = true)

    private fun open(id: String, activeOnly: Boolean): Job {
        val ticket = navigation.incrementAndGet()
        val previous = env.snapshot.value.document?.id
        return env.work("open-session") {
            previous?.let { flushMyNotes(it) }
            publish(id, activeOnly) { navigation.get() == ticket }
        }
    }

    fun load(id: String) {
        val ticket = navigation.incrementAndGet()
        publish(id) { navigation.get() == ticket }
    }

    fun reloadIfOpen(id: String) {
        publish(id) { it.document?.id == id }
    }

    fun showIfIdle(id: String) {
        val ticket = navigation.get()
        publish(id) { navigation.get() == ticket && it.document?.id in listOf(null, id) }
    }

    private fun publish(id: String, activeOnly: Boolean = false, show: (AppSnapshot) -> Boolean) {
        synchronized(env.store) {
            if (!show(env.snapshot.value)) return
            check(!activeOnly || env.store.isActive(id)) { "This meeting is unavailable" }
            val document = readDocument(id)
            env.update { if (show(it)) it.show(document) else it }
        }
    }

    // Recheck at publication: typing (or even a whole debounced save) can race a long document read.
    private fun AppSnapshot.draft(id: String): String? =
        readerNotes.pendingText(id) ?: document?.takeIf { it.id == id }?.myNotes

    private fun AppSnapshot.show(loaded: SessionDocument): AppSnapshot =
        copy(document = loaded.copy(myNotes = draft(loaded.id) ?: loaded.myNotes), error = null)

    private fun readDocument(id: String): SessionDocument {
        val file = env.store.readerFile(id) ?: error("This meeting no longer exists")
        val markdown = file.readText()
        val parsed = MeetingFile.parse(markdown)
        val notes = env.notes.read(id)
        val directory = env.store.audioDirectory(id)
        val audio = recoveredPlayback(directory) ?: directory.listFiles()?.firstOrNull { it.extension == "m4a" }
            ?: directory.listFiles()?.firstOrNull { it.extension == "wav" }
        val editor = com.kiku.pipeline.session.MeetingEditor(env.store)
        val transcript = env.store.transcript(id)
        val detected = transcript
            .filter {
                it.droppedReason == null && !it.hiddenByUser &&
                    (it.displayText.isNotBlank() || it.text.isNotBlank())
            }
            .map { it.speaker }
            .filter { it != com.kiku.core.SpeakerLabel.Unknown && it != com.kiku.core.SpeakerLabel.Unassigned }
            .distinctBy { it.storageKey }
        return SessionDocument(id, parsed.title ?: "Meeting", transcript, audio,
            notes.myNotes, notes.versions, notes.selectedVersion, markdown,
            parsed.frontmatter["x_kiku_title_source"]?.lowercase() ?: "fallback", editor.participants(id),
            detected, editor.canUndo(id), editor.canRedo(id), editor.notesNeedReview(id),
            env.store.transcript(id, includeHidden = true).filter { it.hiddenByUser }.map { it.id }.toSet(),
            tags = parsed.displayTags(),
            transcriptVersions = com.kiku.pipeline.session.TranscriptHistory(env.store).list(id),
            dualRecording = env.store.metadata(id)?.captureTier?.let {
                it != com.kiku.core.CaptureTier.MIC_ONLY
            } == true &&
                java.io.File(env.store.audioDirectory(id), "them.pcm").length() > 0L)
    }

    fun rename(id: String, title: String) = env.work("rename-session") {
        flushMyNotes(id)
        check(env.store.rename(id, title) != null) { "This meeting no longer exists" }
        reloadIfOpen(id); refresh()
    }

    fun myNotes(id: String, text: String) {
        if (env.snapshot.value.document?.id != id) return
        readerNotes.save(id, text)
        env.update { current -> if (current.document?.id == id) current.copy(
            sessions = current.sessions.withMyNotes(id, text),
            archivedMeetings = current.archivedMeetings.withMyNotes(id, text),
            document = current.document.copy(myNotes = text)) else current }
    }

    // The same writer handles debounce, flush and flushAll. Refresh only the affected summary after success.
    private fun persistMyNotes(id: String, text: String) {
        env.notes.saveMyNotes(id, text)
        env.update { current ->
            val latest = current.draft(id) ?: text
            current.copy(sessions = current.sessions.withMyNotes(id, latest),
                archivedMeetings = current.archivedMeetings.withMyNotes(id, latest))
        }
    }

    private fun List<SessionSummary>.withMyNotes(id: String, text: String): List<SessionSummary> {
        val index = indexOfFirst { it.sessionId == id }
        if (index < 0 || this[index].hasMyNotes == text.isNotBlank()) return this
        return toMutableList().apply { this[index] = this[index].withMyNotes(text) }
    }

    private fun SessionSummary.withMyNotes(text: String?): SessionSummary =
        if (text == null) this else copy(hasMyNotes = text.isNotBlank())

    suspend fun flushMyNotes(id: String) = readerNotes.flush(id)
    suspend fun flushAllMyNotes() = readerNotes.flushAll()
    fun discardMyNotes(id: String) = readerNotes.discard(id)

    fun restore(id: String, version: Int) = env.work("restore-notes") {
        flushMyNotes(id); env.notes.restore(id, version); reloadIfOpen(id)
    }
    fun edit(id: String, index: Int, text: String) = env.work("edit-bullet") {
        flushMyNotes(id); env.notes.editBullet(id, index, text); reloadIfOpen(id)
    }

    fun importMeeting(uri: Uri) = env.work("import-meeting") {
        val raw = env.documents.readMeeting(uri)
        val parsed = MeetingFile.parse(raw)
        val id = UUID.randomUUID().toString()
        val start = parsed.frontmatter["date"]?.let {
            runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
        } ?: System.currentTimeMillis()
        val importedNames = mutableMapOf<String, SpeakerId>()
        val lines = parsed.transcript.mapIndexed { index, line -> com.kiku.core.Utterance(
            "$id-import-$index", id, if (line.speaker == "You") com.kiku.core.Stream.ME else com.kiku.core.Stream.THEM,
            when (line.speaker) {
                "You" -> SpeakerLabel.You
                "You?" -> SpeakerLabel.UncertainYou
                "Them" -> SpeakerLabel.Them
                "Speaker unknown" -> SpeakerLabel.Unknown
                "Unknown" -> SpeakerLabel.Unassigned
                "Overlapping speech" -> SpeakerLabel.Overlap
                "Speaker (mic)" -> SpeakerLabel.MicrophoneOther
                else -> if (line.speaker.startsWith("maybe ")) {
                    SpeakerLabel.Maybe(SpeakerId("import-$index"), line.speaker.removePrefix("maybe "))
                } else {
                    val person = importedNames.getOrPut(line.speaker) { SpeakerId("$id-import-$index") }
                    SpeakerLabel.Named(person, line.speaker)
                }
            }, line.text, startMs = line.startMs,
            endMs = parsed.transcript.getOrNull(index + 1)?.startMs ?: line.startMs + 1000)
        }
        require(lines.isNotEmpty()) { "No valid transcript lines were found in the selected meeting" }
        val title = parsed.title ?: "Meeting"
        val meta = com.kiku.core.SessionMeta(id, start, start + lines.maxOf { it.endMs },
            participants = parsed.participants, phase = com.kiku.core.SessionPhase.DONE)
        env.store.writeMeeting(meta, title, null, lines)
        env.store.updateContent(id) { MeetingPatch.metadata(raw, mapOf("x_kiku_session_id" to id)) }
        lines.forEach { check(env.store.append(SessionEvent.Heard(it))) }
        refresh(); load(id)
    }

    fun export(id: String) = env.work("export-options") {
        val source = MeetingExport(env.store, id).source(env.preferences.contains("notes-folder"))
        env.update { current ->
            when (current.pendingExport?.status) {
                null, ExportStatus.SAVED -> current.copy(pendingExport = source)
                else -> current
            }
        }
    }

    fun dismissExport() {
        env.update { if (it.pendingExport?.status == ExportStatus.WRITING) it else it.copy(pendingExport = null) }
    }

    @Suppress("TooGenericExceptionCaught") // Provider errors may contain private paths. Keep the retry in the sheet.
    fun finishExport(id: String, options: ExportOptions, saveTo: Uri?) {
        val source = env.snapshot.value.pendingExport ?: return
        if (source.sessionId != id || source.status !in setOf(ExportStatus.READY, ExportStatus.FAILED)) return
        val writing = source.copy(status = ExportStatus.WRITING)
        env.update { it.copy(pendingExport = writing) }
        env.work("export") {
            val result = try {
                if (options.format == ExportFormat.MEETING) flushMyNotes(id)
                val meeting = MeetingExport(env.store, id)
                val write: (OutputStream) -> Unit = { meeting.write(options, it) }
                when {
                    saveTo != null -> env.documents.saveAs(saveTo, write)
                    options.toNotesFolder -> saveToNotesFolder(id, write)
                    else -> env.documents.share(options.format, write)
                }
                if (saveTo != null || options.toNotesFolder) source.copy(status = ExportStatus.SAVED) else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                source.copy(status = ExportStatus.FAILED)
            }
            env.update { if (it.pendingExport == writing) it.copy(pendingExport = result) else it }
        }
    }

    private suspend fun saveToNotesFolder(id: String, write: (OutputStream) -> Unit) {
        val folder = checkNotNull(env.preferences.getString("notes-folder", null))
        val file = checkNotNull(env.store.fileFor(id))
        val date = env.store.metadata(id)?.startedAtMs?.let {
            Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        }
        env.documents.mirror(Uri.parse(folder), file.name, date, write)
    }
}
