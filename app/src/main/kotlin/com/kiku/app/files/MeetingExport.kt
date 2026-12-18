package com.kiku.app.files

import com.kiku.core.Utterance
import com.kiku.pipeline.session.SessionStore
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.Locale

/** Neither a title (often derived from names) nor a private session id belongs in a suggested filename. */
enum class ExportFormat(val fileName: String, val mimeType: String) {
    TEXT("transcript.txt", "text/plain"),
    MARKDOWN("transcript.md", "text/markdown"),
    SRT("transcript.srt", "application/x-subrip"),
    MEETING("meeting.md", "text/markdown"),
    M4A("recording.m4a", "audio/mp4"),
    WAV("recording.wav", "audio/wav");

    val isAudio: Boolean get() = this == M4A || this == WAV
    val isTranscript: Boolean get() = this != MEETING && !isAudio
}

data class ExportOptions(
    val format: ExportFormat,
    val speakerLabels: Boolean = format == ExportFormat.MEETING,
    val timestamps: Boolean = format == ExportFormat.MEETING || format == ExportFormat.SRT,
    val toNotesFolder: Boolean = false
) : java.io.Serializable {
    init {
        require(!toNotesFolder || format == ExportFormat.MEETING)
        require(format != ExportFormat.MEETING || speakerLabels && timestamps)
        require(format != ExportFormat.SRT || timestamps)
        require(!format.isAudio || !speakerLabels && !timestamps)
    }
}

enum class ExportStatus { READY, WRITING, FAILED, SAVED }

/** Only the choice of formats crosses into UI state, not the file, transcript or notes. */
data class ExportSource(
    val sessionId: String,
    val title: String,
    val hasTranscript: Boolean,
    val audio: ExportFormat?,
    val hasNotesFolder: Boolean = false,
    val status: ExportStatus = ExportStatus.READY
) {
    init { require(audio == null || audio.isAudio) }
}

/** Read a fresh projection on the I/O dispatcher. Never derive a transcript by redacting the meeting file. */
internal class MeetingExport(private val store: SessionStore, private val id: String) {
    fun source(hasNotesFolder: Boolean = false): ExportSource {
        val meta = checkNotNull(store.metadata(id)) { "Meeting no longer exists" }
        val audio = listOf(ExportFormat.M4A, ExportFormat.WAV).firstOrNull { recording(it) != null }
        return ExportSource(id, meta.title?.text ?: "Meeting", lines().any(), audio, hasNotesFolder)
    }

    fun write(options: ExportOptions, output: OutputStream) {
        val file = checkNotNull(store.fileFor(id)) { "Meeting no longer exists" }
        when (options.format) {
            ExportFormat.MEETING -> output.write(DocumentAccess.publicMarkdown(file.readText()).toByteArray())
            ExportFormat.M4A, ExportFormat.WAV -> {
                val audio = checkNotNull(recording(options.format)) { "Recording no longer available" }
                audio.inputStream().use { it.copyTo(output) }
            }
            else -> writeTranscript(options, output)
        }
    }

    private fun recording(format: ExportFormat): File? {
        val directory = store.audioDirectory(id)
        val extension = format.fileName.substringAfterLast('.')
        return directory.listFiles()?.firstOrNull {
            it.extension == extension && it.isFile && it.length() > 0 && !Files.isSymbolicLink(it.toPath())
        }
    }

    private fun lines() = store.transcript(id).asSequence().filter {
        !it.hiddenByUser && it.droppedReason == null && it.displayText.isNotBlank()
    }

    private fun writeTranscript(options: ExportOptions, output: OutputStream) {
        val writer = output.bufferedWriter()
        val subtitle = options.format == ExportFormat.SRT
        val markdown = options.format == ExportFormat.MARKDOWN
        val turns = lines().iterator()
        check(turns.hasNext()) { "No transcript to export" }
        for ((index, turn) in turns.withIndex()) {
            if (index > 0 && (subtitle || markdown)) writer.appendLine()
            if (subtitle) {
                writer.appendLine((index + 1).toString())
                writer.appendLine(turn.subtitleTimes())
            } else if (options.timestamps) {
                writer.append("[${clock(turn.startMs.coerceAtLeast(0))}] ")
            }
            if (options.speakerLabels) {
                val name = turn.speaker.display.replace(lineBreaks, " ")
                writer.append(if (markdown) "**$name:** " else "$name: ")
            }
            // A blank line would terminate an SRT cue and turn arbitrary words into a fake cue header.
            writer.appendLine(if (subtitle) turn.displayText.replace(lineBreaks, " ") else turn.displayText)
        }
        writer.flush()
    }

    private fun Utterance.subtitleTimes(): String {
        val start = startMs.coerceIn(0, Long.MAX_VALUE - 1)
        val end = endMs.coerceAtLeast(start + 1)
        return "${clock(start, true)} --> ${clock(end, true)}"
    }

    private fun clock(ms: Long, precise: Boolean = false): String {
        val seconds = ms / 1000
        val time = "%02d:%02d:%02d".format(Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60)
        return if (precise) time + ",%03d".format(Locale.ROOT, ms % 1000) else time
    }

    private val lineBreaks = Regex("[\r\n]+")
}
