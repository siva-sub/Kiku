package com.kiku.app.controller

import com.kiku.app.audio.AudioVersion
import com.kiku.core.CaptureTier
import com.kiku.core.SessionMeta
import com.kiku.core.SessionPhase
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.audio.Mixdown
import com.kiku.pipeline.audio.PcmTape
import com.kiku.pipeline.session.SessionEvent
import com.kiku.pipeline.session.SessionStore
import com.kiku.pipeline.session.SessionTrash
import com.kiku.pipeline.session.TranscriptHistory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class InterruptedMeetingTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { SessionStore(folder.root) }
    private val mic = ShortArray(16_000) { (it - 8100).toShort() }
    private val phone = ShortArray(20_000) { (9400 - it).toShort() }

    private fun recorded(id: String, tier: CaptureTier = CaptureTier.MIC_ONLY): File {
        val meta = SessionMeta(id, 100_000, captureTier = tier, phase = SessionPhase.RECORDING)
        store.writeMeeting(meta, "Planning", null, emptyList())
        val directory = store.audioDirectory(id)
        PcmTape(File(directory, "me.pcm")).append(mic)
        if (tier != CaptureTier.MIC_ONLY) PcmTape(File(directory, "them.pcm")).append(phone)
        return directory
    }

    @Test fun recordOnlyWithoutAJournalBecomesPlayableAndCanBeRemovedFromTheQueue() {
        val directory = recorded("record")
        val reopened = SessionStore(folder.root)
        assertEquals(listOf("record"), recoverInterruptedMeetings(reopened) { false })
        assertTrue(reopened.isActive("record"))
        val audio = File(directory, "meeting.wav")
        assertArrayEquals(Mixdown.wavHeader(mic.size * 2, 1) + File(directory, "me.pcm").readBytes(),
            audio.readBytes())
        assertEquals(1000L, reopened.metadata("record")?.durationMs)
        assertTrue(reopened.transcript("record").isEmpty())
        val pending = DeferredSpeech(directory)
        assertEquals(AudioVersion.ORIGINAL, pending.requested())
        assertTrue(pending.clear())
        assertTrue(recoverInterruptedMeetings(reopened) { false }.isEmpty())
        assertFalse(pending.exists)
    }

    @Test fun liveCaptureKeepsBothOriginalClocksAndCommittedWordsWithoutStartingSpeech() {
        val directory = recorded("live", CaptureTier.PLAYBACK)
        val line = Utterance("turn", "live", Stream.ME, SpeakerLabel.You, "Next item", startMs = 12, endMs = 982)
        assertTrue(store.append(SessionEvent.Phase("live", 100_000, SessionPhase.RECORDING, "Started")))
        assertTrue(store.append(SessionEvent.Heard(line)))
        val journal = store.jsonl("live")
        journal.writeText(journal.readText().trimEnd())
        val reopened = SessionStore(folder.root)
        assertEquals(listOf("live"), recoverInterruptedMeetings(reopened) { false })
        assertTrue(reopened.isActive("live"))
        assertEquals(listOf(line), reopened.transcript("live"))
        assertEquals(1250L, reopened.metadata("live")?.durationMs)
        assertEquals(1, reopened.list().single().utteranceCount)
        val expected = folder.newFile("reference.wav")
        Mixdown.writeWav(expected, Mixdown.interleave(mic, phone))
        val playback = File(directory, "meeting.wav")
        assertArrayEquals(expected.readBytes(), playback.readBytes())
        assertArrayEquals(mic, PcmTape(File(directory, "me.pcm")).read())
        assertArrayEquals(phone, PcmTape(File(directory, "them.pcm")).read())
        val version = DeferredSpeech(directory).requested()
        assertEquals(AudioVersion.ORIGINAL, version)
        val tracks = checkNotNull(retainedChannels(directory, CaptureTier.PLAYBACK, playback, version))
        assertEquals(mic.size.toLong(), tracks.getValue(Stream.ME).sampleCount)
        assertEquals(phone.size.toLong(), tracks.getValue(Stream.THEM).sampleCount)
        val replay = line.copy(id = "new", text = "New version")
        TranscriptHistory(reopened).publish("live", "local", listOf(replay), listOf(line))
        assertEquals(listOf(replay), reopened.transcript("live"))
    }

    @Test fun noRecoveryDuringAnotherCaptureOrIfItStartsWhileWriting() {
        val directory = recorded("active")
        assertTrue(recoverInterruptedMeetings(store) { true }.isEmpty())
        var checks = 0
        assertTrue(recoverInterruptedMeetings(store) { ++checks > 2 }.isEmpty())
        assertFalse(File(directory, "meeting.wav").exists())
        assertFalse(DeferredSpeech(directory).exists)
        assertFalse(store.isActive("active"))
    }

    @Test fun neverPromotePreRollTrashArchiveImportsOrAnAlreadyFinalizedMeeting() {
        PcmTape(File(store.audioDirectory("preroll"), "me.pcm")).append(mic)
        recorded("trash")
        assertTrue(SessionTrash(store).move("trash"))
        val archived = recorded("archived")
        assertTrue(store.archive("archived"))
        val imported = recorded("import")
        store.writeMeeting(SessionMeta("import", 100_000, phase = SessionPhase.TRANSCRIBING),
            "Import", null, emptyList())
        val complete = recorded("done")
        store.writeMeeting(SessionMeta("done", 100_000, 101_000, phase = SessionPhase.DONE),
            "Done", null, emptyList())
        File(complete, "me.pcm").writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(store.append(SessionEvent.Phase("done", 101_000, SessionPhase.SAVING, "Saving")))
        assertTrue(recoverInterruptedMeetings(store) { false }.isEmpty())
        assertTrue(SessionTrash(store).restore("trash"))
        for (directory in listOf(complete, archived, imported, store.audioDirectory("preroll"),
            store.audioDirectory("trash"))) {
            assertFalse(File(directory, "meeting.wav").exists())
            assertFalse(DeferredSpeech(directory).exists)
        }
    }

    @Test fun retryAfterInterruptedStopPreservesTheQueueChoiceAndPriorContainer() {
        val directory = recorded("retry", CaptureTier.PLAYBACK)
        val partial = File(directory, "meeting.m4a").apply { writeBytes(byteArrayOf(9)) }
        val wave = File(directory, "meeting.wav")
        Mixdown.writeWav(wave, Mixdown.interleave(mic, phone))
        DeferredSpeech(directory).queue(room = true)
        assertEquals(listOf("retry"), recoverInterruptedMeetings(store) { false })
        assertEquals(AudioVersion.ROOM, DeferredSpeech(directory).requested())
        assertArrayEquals(byteArrayOf(9), partial.readBytes())
        assertEquals(File(directory, "meeting.wav"), recoveredPlayback(directory))
    }

    @Test fun anUnsafeOrEmptyTapeDoesNotHideAnotherMeetingWithUsefulAudio() {
        val bad = recorded("link", CaptureTier.PLAYBACK)
        val foreign = folder.newFile("outside")
        val link = File(bad, "them.pcm")
        Files.delete(link.toPath())
        Files.createSymbolicLink(link.toPath(), foreign.toPath())
        File(recorded("empty"), "me.pcm").writeBytes(byteArrayOf())
        val usable = recorded("ok", CaptureTier.PLAYBACK)
        File(usable, "them.pcm").writeBytes(byteArrayOf())
        assertEquals(listOf("ok"), recoverInterruptedMeetings(store) { false })
        assertEquals(44 + 2L * mic.size, File(usable, "meeting.wav").length())
        assertEquals(setOf("link", "empty"), store.recoverable().toSet())
        assertEquals(0L, foreign.length())
    }
}
