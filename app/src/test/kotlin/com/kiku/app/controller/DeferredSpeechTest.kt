package com.kiku.app.controller

import com.kiku.app.audio.AudioVersion
import com.kiku.app.capture.CaptureRequest
import com.kiku.core.CaptureTier
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DeferredSpeechTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun metadataStaysWithTheOriginalAndOnlyExplicitCompletionClearsIt() {
        val audio = folder.newFolder("audio")
        val tape = File(audio, "me.pcm").apply { writeBytes(byteArrayOf(1, 2)) }
        val pending = DeferredSpeech(audio)
        assertFalse(pending.exists)
        pending.queue(room = true)
        assertTrue(DeferredSpeech(audio).exists)
        assertEquals(AudioVersion.ROOM, DeferredSpeech(audio).requested())
        assertTrue(DeferredSpeech(audio).clear())
        assertFalse(pending.exists)
        pending.queue(room = false)
        assertEquals(AudioVersion.ORIGINAL, pending.requested())
        assertEquals(2L, tape.length())
    }

    @Test fun neverFollowForeignDirectoryForQueueWrites() {
        val external = folder.newFolder("outside")
        val link = File(folder.root, "link")
        Files.createSymbolicLink(link.toPath(), external.toPath())
        assertTrue(runCatching { DeferredSpeech(link).queue(false) }.isFailure)
        assertTrue(external.listFiles()!!.isEmpty())
    }

    @Test fun roomIsDualAndLocalAndReplacesIrreversibleVoiceFiltering() {
        val both = CaptureRequest("a", CaptureTier.PLAYBACK, personalMic = true,
            noiseSuppression = true, communicationEffects = true)
        val room = both.forMeeting(local = true, room = true, recordOnly = false)
        assertTrue(room.roomRecovery)
        assertFalse(room.noiseSuppression || room.communicationEffects || room.personalMic)
        assertFalse(both.forMeeting(false, true, false).roomRecovery)
        val one = both.copy(tier = CaptureTier.MIC_ONLY)
        assertFalse(one.forMeeting(true, true, false).roomRecovery)
        val paused = one.forMeeting(true, false, true)
        assertFalse(paused.noiseSuppression || paused.personalMic)
    }
}
