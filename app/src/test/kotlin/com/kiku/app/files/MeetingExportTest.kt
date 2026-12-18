package com.kiku.app.files

import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.session.NotesStore
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream

class MeetingExportTest {
    @get:Rule val root = TemporaryFolder()
    private val meta = SessionMeta("private-id", 0, participants = listOf("Private roster"))
    private val line = Utterance("u1", meta.id, Stream.THEM, SpeakerLabel.Named(SpeakerId("p"), "Alex"),
        "raw", cleaned = "stale", correctedText = "Hi Alex and Zoë!", startMs = 3_723_004, endMs = 3_725_600)
    private lateinit var store: SessionStore
    private lateinit var meeting: MeetingExport

    @Before
    fun setUp() {
        store = SessionStore(root.root)
        meeting = MeetingExport(store, meta.id)
        store.writeMeeting(meta, "Secret title", MeetingNotes("Sensitive summary"), listOf(line))
        NotesStore(store).saveMyNotes(meta.id, "Do not share")
    }

    private fun transcript() {
        listOf(
            line,
            line.copy(id = "u2", correctedText = "Hidden", hiddenByUser = true),
            line.copy(id = "u3", correctedText = "Echo", droppedReason = "echo"),
            line.copy(id = "u4", correctedText = "   "),
            line.copy(id = "u5", speaker = SpeakerLabel.You, correctedText = null, cleaned = "Thanks.",
                startMs = 3_726_007, endMs = 3_726_007)
        ).forEach { assertTrue(store.append(SessionEvent.Heard(it))) }
    }

    private fun text(options: ExportOptions): String = ByteArrayOutputStream().also {
        meeting.write(options, it)
    }.toString("UTF-8")

    @Test
    fun noLabelFormatsIncludeOnlyVisibleWordsIncludingSpokenNames() {
        transcript()
        assertEquals("Hi Alex and Zoë!\nThanks.\n", text(ExportOptions(ExportFormat.TEXT)))
        assertEquals("Hi Alex and Zoë!\n\nThanks.\n", text(ExportOptions(ExportFormat.MARKDOWN)))
        assertEquals("[01:02:03] Hi Alex and Zoë!\n[01:02:06] Thanks.\n",
            text(ExportOptions(ExportFormat.TEXT, timestamps = true)))
        assertEquals("1\n01:02:03,004 --> 01:02:05,600\nHi Alex and Zoë!\n\n" +
            "2\n01:02:06,007 --> 01:02:06,008\nThanks.\n", text(ExportOptions(ExportFormat.SRT)))
    }

    @Test
    fun transcriptLabelsAndTimestampsAreIndependentAndNeverIncludeNotes() {
        transcript()
        assertEquals("Alex: Hi Alex and Zoë!\nYou: Thanks.\n",
            text(ExportOptions(ExportFormat.TEXT, speakerLabels = true)))
        assertEquals("[01:02:03] **Alex:** Hi Alex and Zoë!\n\n[01:02:06] **You:** Thanks.\n",
            text(ExportOptions(ExportFormat.MARKDOWN, speakerLabels = true, timestamps = true)))
        assertTrue(text(ExportOptions(ExportFormat.SRT, speakerLabels = true)).contains("Alex: Hi Alex and Zoë!"))
    }

    @Test
    fun onlyMeetingMarkdownContainsTheTitleRosterAndNotesAndCannotBeRequestedAsLabelFree() {
        val body = text(ExportOptions(ExportFormat.MEETING))
        assertTrue(body.contains("Secret title") && body.contains("Private roster"))
        assertTrue(body.contains("Do not share") && body.contains("Sensitive summary"))
        assertFalse(body.contains("x_kiku_"))
        assertThrows(IllegalArgumentException::class.java) {
            ExportOptions(ExportFormat.MEETING, speakerLabels = false)
        }
        assertThrows(IllegalArgumentException::class.java) { ExportOptions(ExportFormat.TEXT, toNotesFolder = true) }
    }

    @Test
    fun missingAudioAndEmptyTranscriptNeverFallBackToMeetingMarkdown() {
        store.writeMeeting(meta, "No transcript", null, emptyList())
        val source = meeting.source()
        assertFalse(source.hasTranscript)
        assertNull(source.audio)
        assertThrows(IllegalStateException::class.java) { text(ExportOptions(ExportFormat.TEXT)) }
        assertThrows(IllegalStateException::class.java) { text(ExportOptions(ExportFormat.M4A)) }
    }

    @Test
    fun audioCopiesOnlyTheSelectedRecordingAndUsesGenericFilenames() {
        val directory = store.audioDirectory(meta.id).apply { mkdirs() }
        directory.resolve("raw.pcm").writeText("private")
        assertNull(meeting.source().audio)
        val bytes = byteArrayOf(42, -1, 127, 8)
        directory.resolve("secret-name.wav").writeBytes(bytes)
        assertEquals(ExportFormat.WAV, meeting.source().audio)
        assertEquals("audio/wav", ExportFormat.WAV.mimeType)
        val wav = ByteArrayOutputStream()
        meeting.write(ExportOptions(ExportFormat.WAV), wav)
        assertArrayEquals(bytes, wav.toByteArray())
        directory.resolve("secret-name.m4a").writeBytes(bytes)
        assertEquals(ExportFormat.M4A, meeting.source().audio)
        assertEquals("audio/mp4", ExportFormat.M4A.mimeType)
        assertEquals("recording.m4a", ExportFormat.M4A.fileName)
        val output = ByteArrayOutputStream()
        meeting.write(ExportOptions(ExportFormat.M4A), output)
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test
    fun theAvailableFormatMustMatchAnActualRecording() {
        assertThrows(IllegalArgumentException::class.java) {
            ExportSource(meta.id, "Meeting", false, ExportFormat.MEETING)
        }
    }
}
