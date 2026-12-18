package com.kiku.app.controller

import com.kiku.app.security.Aead
import com.kiku.app.security.VoiceprintStore
import com.kiku.core.NameSource
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerCorrectionScope
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.SpeechCue
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.core.Voiceprint
import com.kiku.pipeline.session.MeetingEditor
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import com.kiku.pipeline.session.TranscriptHistory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ProfileSampleTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val person = SpeakerId("p1")
    private val voices by lazy {
        val fake = object : Aead {
            override fun seal(plaintext: ByteArray, aad: ByteArray) = plaintext
            override fun open(ciphertext: ByteArray, aad: ByteArray) = ciphertext
        }
        VoiceprintStore(tmp.newFolder("profiles"), fake).apply {
            upsert(SpeakerProfile(person, "Kim", NameSource.TYPED, createdAtMs = 1, isOwner = true),
                Voiceprint(person, floatArrayOf(1f), 0.0, 3, "fixture", 1))
        }
    }
    private val meeting = SessionMeta("m1", 1000, 61000, phase = SessionPhase.DONE)
    private val line = Utterance("u", meeting.id, Stream.ME, SpeakerLabel.Named(person, "Past name"),
        "Good morning", startMs = 1000, endMs = 4000)

    private fun save(vararg turns: Utterance, meta: SessionMeta = meeting): File {
        val rows = turns.map { it.copy(sessionId = meta.id) }
        for (row in rows) assertTrue(store.append(SessionEvent.Heard(row)))
        store.writeMeeting(meta, meta.id, null, rows)
        val directory = store.audioDirectory(meta.id).apply { mkdirs() }
        // Only file ownership and timestamps are resolved; no audio is encoded or decoded.
        return File(directory, "meeting.m4a").apply { writeText("container marker") }
    }

    private fun sample(busy: () -> Boolean = { false }) = runBlocking {
        store.profileSample(person, voices, busy)
    }

    @Test fun `exact historical id wins over a namesake a guess or the current owner`() {
        val file = save(line,
            line.copy(id = "other", speaker = SpeakerLabel.Named(SpeakerId("p2"), "Kim"), startMs = 4000, endMs = 6000),
            line.copy(id = "guess", speaker = SpeakerLabel.Maybe(person, "Kim"), startMs = 6000, endMs = 8000),
            line.copy(id = "owner", speaker = SpeakerLabel.You, startMs = 8000, endMs = 10000))
        assertEquals(ProfileSample(file, 1000, 4000), sample())
        assertTrue(MeetingEditor(store).hideUtterance(meeting.id, line.id))
        assertNull(sample())
    }

    @Test fun `reassignment link changes timing and undo follow the current meeting not raw labels`() {
        val file = save(line)
        val editor = MeetingEditor(store)
        val scope = SpeakerCorrectionScope.Utterances(setOf(line.id))
        val participant = editor.assignNewParticipant(meeting.id, "Kim", scope)
        assertNull(sample())
        assertTrue(editor.linkParticipantProfile(meeting.id, participant.id, person))
        assertTrue(editor.retimeTranscript(meeting.id, line.id, 1500, 3000))
        assertEquals(ProfileSample(file, 1500, 3000), sample())
        assertTrue(editor.linkParticipantProfile(meeting.id, participant.id, null))
        assertNull(sample())
        assertTrue(editor.undo(meeting.id))
        assertEquals(ProfileSample(file, 1500, 3000), sample())
    }

    @Test fun `a replaced transcript cannot supply a stale identity`() {
        save(line)
        TranscriptHistory(store).publish(meeting.id, "new",
            listOf(line.copy(id = "new-u", speaker = SpeakerLabel.Unknown)), listOf(line))
        assertNull(sample())
    }

    @Test fun `overlapping speech stays unsafe even after hiding or assigning a mixed line`() {
        save(line, line.copy(id = "second", stream = Stream.THEM, startMs = 3999, endMs = 6000),
            line.copy(id = "mixed", speaker = SpeakerLabel.Overlap, startMs = 8000, endMs = 11000))
        assertNull(sample())
        val editor = MeetingEditor(store)
        assertTrue(editor.hideUtterance(meeting.id, "second"))
        editor.assignNewParticipant(meeting.id, "Kim", SpeakerCorrectionScope.Utterances(setOf("mixed")), person)
        assertNull(sample())
    }

    @Test fun `assigning a mixed turn in a new transcript does not isolate the audio`() {
        save(line)
        val mixed = line.copy(id = "new-u", speaker = SpeakerLabel.Overlap)
        TranscriptHistory(store).publish(meeting.id, "new", listOf(mixed), listOf(line))
        MeetingEditor(store).assignNewParticipant(meeting.id, "Kim",
            SpeakerCorrectionScope.Utterances(setOf(mixed.id)), person)
        assertNull(sample())
    }

    @Test fun `an echo spoils a sample but an earlier decode of the same words does not`() {
        val file = save(line, line.copy(id = "live", droppedReason = "superseded by the accurate pass"))
        assertEquals(ProfileSample(file, 1000, 4000), sample())
        assertTrue(store.append(SessionEvent.Heard(line.copy(id = "echo", stream = Stream.THEM,
            droppedReason = "echo: text matched remote"))))
        assertNull(sample())
    }

    @Test fun `rejects echo hidden typed imported empty short and out of bounds turns`() {
        save(line.copy(droppedReason = "echo"),
            line.copy(id = "hidden", hiddenByUser = true, startMs = 4000, endMs = 6000),
            line.copy(id = "typed", source = UtteranceSource.MANUAL, startMs = 6000, endMs = 8000),
            line.copy(id = "import", source = UtteranceSource.IMPORTED, startMs = 8000, endMs = 10000),
            line.copy(id = "empty", text = "  ", startMs = 10000, endMs = 12000),
            line.copy(id = "short", startMs = 12000, endMs = 13499),
            line.copy(id = "outside", startMs = 61000, endMs = 65000))
        assertNull(sample())
    }

    @Test fun `a corrupt clock cannot wrap into a valid playback range`() {
        save(line.copy(endMs = Long.MIN_VALUE))
        assertNull(sample())
    }

    @Test fun `prefers clear speech to a later turn containing music`() {
        val file = save(line, line.copy(id = "noisy", startMs = 5000, endMs = 8000,
            speechCues = listOf(SpeechCue("music", 5500, 7000, "fixture"))))
        assertEquals(ProfileSample(file, 1000, 4000), sample())
    }

    @Test fun `prefers a whole recent turn then caps a longer one without creating clips`() {
        val file = save(line, line.copy(id = "long", startMs = 5000, endMs = 15000))
        assertEquals(ProfileSample(file, 1000, 4000), sample())
        assertTrue(MeetingEditor(store).hideUtterance(meeting.id, line.id))
        assertEquals(ProfileSample(file, 5000, 10000), sample())
        assertEquals(listOf(file), file.parentFile?.listFiles()?.toList())
    }

    @Test fun `only active completed saved meetings can supply audio newest first`() {
        val first = save(line)
        val latest = save(line, meta = meeting.copy(id = "m2", startedAtMs = 2000))
        assertEquals(ProfileSample(latest, 1000, 4000), sample())
        assertTrue(store.archive("m2"))
        assertEquals(ProfileSample(first, 1000, 4000), sample())
        assertTrue(SessionTrash(store).move(meeting.id))
        save(line, meta = meeting.copy(id = "draft", phase = SessionPhase.IDLE))
        save(line, meta = meeting.copy(id = "open", endedAtMs = null))
        save(line, meta = meeting.copy(id = "recover"))
        assertTrue(store.append(SessionEvent.Phase("recover", 3000, SessionPhase.SAVING)))
        assertNull(sample())
    }

    @Test fun `only a real nonempty local recording qualifies never raw or linked files`() {
        val file = save(line)
        file.writeText("")
        File(file.parentFile, "me.pcm").writeText("raw marker")
        val wav = File(file.parentFile, "meeting.wav")
        val other = tmp.newFile("elsewhere.wav").apply { writeText("other marker") }
        Files.createSymbolicLink(wav.toPath(), other.toPath())
        assertNull(sample())
        Files.delete(wav.toPath())
        wav.writeText("container marker")
        assertEquals(ProfileSample(wav, 1000, 4000), sample())
    }

    @Test fun `recording and deleted profiles veto playback even with a saved matching id`() {
        save(line)
        assertNull(sample { true })
        var busy = false
        assertNull(sample { busy.also { busy = true } })
        voices.delete(person)
        assertNull(sample())
    }
}
