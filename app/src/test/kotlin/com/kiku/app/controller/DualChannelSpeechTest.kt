package com.kiku.app.controller

import com.kiku.app.audio.AudioCopies
import com.kiku.app.audio.AudioVersion
import com.kiku.core.CaptureTier
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.asr.LiveSegment
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.asr.VadSegmentEvent
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.audio.PcmTape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

class DualChannelSpeechTest {
    @get:Rule val temp = TemporaryFolder()

    private val mic = LiveSegment(SpeechSpan("m", Stream.ME, 0, 16_000, 16_000), "The train is leaving")
    private val room = Utterance("m", "s", Stream.ME, SpeakerLabel.Unknown, mic.text, startMs = 0, endMs = 1_000)
    private val remote = Utterance("p", "s", Stream.THEM, SpeakerLabel.Them, "Train leaves",
        startMs = 100, endMs = 1_100)

    private fun tapes(): Map<Stream, AudioSource> {
        val playback = FloatArray(16_000) { (it % 101 - 50) / 250f }
        return mapOf(
            Stream.THEM to FloatArrayAudioSource(playback),
            Stream.ME to FloatArrayAudioSource(FloatArray(playback.size) { playback[it] * 0.2f })
        )
    }

    @Test fun `an acoustic match alone cannot suppress the only recognized words`() {
        val gate = PlaybackEchoes()
        assertFalse(gate.isPlaybackCopy(mic, tapes(), emptyList()))
        assertTrue(gate.isCandidate(mic.span.id))
        val unusable = listOf(room, remote.copy(text = " "), remote.copy(cleaned = ""),
            remote.copy(droppedReason = "removed"), remote.copy(hiddenByUser = true),
            remote.copy(startMs = 1_000), remote.copy(startMs = 500, endMs = 500))
        assertFalse(gate.isPlaybackCopy(mic, tapes(), unusable))
        assertFalse(unusable.any { gate.confirmedBy(room, it) })
    }

    @Test fun `a real echo with recognition drift is dropped in either arrival order`() {
        val gate = PlaybackEchoes()
        assertFalse(gate.isPlaybackCopy(mic, tapes(), emptyList()))
        assertTrue(gate.confirmedBy(room, remote))
        assertTrue(PlaybackEchoes().isPlaybackCopy(mic, tapes(), listOf(remote)))
    }

    @Test fun `a sliver of playback or unrelated words cannot erase a correlated room turn`() {
        for (other in listOf(remote.copy(startMs = 975), remote.copy(text = "Change the date"),
            remote.copy(text = "..."))) {
            val gate = PlaybackEchoes()
            assertFalse(gate.isPlaybackCopy(mic, tapes(), listOf(other)))
            assertTrue(gate.isCandidate(mic.span.id))
            assertFalse(gate.confirmedBy(room, other))
            assertEquals(room, gate.markFinal(room, tapes(), listOf(other)))
        }
    }

    @Test fun `a correlated room correction is not an acoustic duplicate`() {
        val correction = "The train is not leaving"
        val playback = remote.copy(text = mic.text)
        val gate = PlaybackEchoes()
        assertFalse(gate.isPlaybackCopy(mic.copy(text = correction), tapes(), listOf(playback)))
        assertFalse(gate.confirmedBy(room.copy(text = correction), playback))
    }

    @Test fun `a short exact playback copy still drops with matching audio`() {
        val answer = mic.copy(text = "All right.")
        val playback = remote.copy(text = "All right!")
        assertTrue(PlaybackEchoes().isPlaybackCopy(answer, tapes(), listOf(playback)))
    }

    @Test fun `conflicting words survive correlated audio in both arrival orders and the final pass`() {
        val conflicts = listOf(
            "No, train leaves" to "Yes, train leaves",
            "You called Maya yesterday" to "Who called Maya yesterday",
            "They cancelled contracts" to "They cancelled contributions"
        )
        for ((local, phone) in conflicts) {
            val gate = PlaybackEchoes()
            val playback = remote.copy(text = phone)
            val line = room.copy(text = local)
            assertFalse(local, gate.isPlaybackCopy(mic.copy(text = local), tapes(), listOf(playback)))
            assertTrue(gate.isCandidate(line.id))
            assertFalse(gate.confirmedBy(line, playback))
            assertEquals(line, gate.markFinal(line, tapes(), listOf(playback)))
        }
    }

    @Test fun `a missing playback read keeps the room turn without swallowing cancellation`() {
        fun failing(failure: Exception) = tapes() + (Stream.THEM to object : AudioSource {
            override val sampleCount = 16_000L
            override fun read(startSample: Long, count: Int): FloatArray = throw failure
        })
        val gate = PlaybackEchoes()
        assertFalse(gate.isPlaybackCopy(mic, failing(IOException()), listOf(remote)))
        assertThrows(CancellationException::class.java) {
            gate.isPlaybackCopy(mic, failing(CancellationException()), listOf(remote))
        }
    }

    @Test fun `a disputed or separated room voice cannot be dropped based on its original mixture`() {
        for (turn in listOf(mic.copy(sourceIndex = 1), mic.copy(anonymousPrimary = true),
            mic.copy(unresolvedOverlap = true))) {
            val gate = PlaybackEchoes()
            assertFalse(gate.isPlaybackCopy(turn, tapes(), listOf(remote)))
            assertFalse(gate.confirmedBy(room, remote))
            assertFalse(gate.canCompareWords(room.id))
            assertFalse(gate.isCandidate(room.id))
        }
    }

    @Test fun `only decoded matching playback words can hide a final mic copy`() {
        val gate = PlaybackEchoes()
        val blank = listOf(remote.copy(text = ""))
        val visible = listOf(remote)
        assertEquals(room, gate.markFinal(room, tapes(), blank))
        assertEquals(room.copy(droppedReason = PLAYBACK_ECHO), gate.markFinal(room, tapes(), visible))
        assertEquals(remote, gate.markFinal(remote, tapes(), visible))
    }

    @Test fun `local replay reads the original channels in capture order without downmixing`() {
        val root = temp.newFolder()
        PcmTape(File(root, "me.pcm")).append(shortArrayOf(1024, 768))
        PcmTape(File(root, "them.pcm")).append(shortArrayOf(-1024, -768))
        val sources = requireNotNull(retainedChannels(root, CaptureTier.PLAYBACK))
        assertEquals(listOf(Stream.THEM, Stream.ME), sources.keys.toList())
        assertEquals(0.03125f, sources.getValue(Stream.ME).read(0, 2).first())
        assertEquals(-0.03125f, sources.getValue(Stream.THEM).read(0, 2).first())
        assertNull(retainedChannels(root, CaptureTier.MIC_ONLY))
    }

    @Test fun `missing or truncated playback falls back to normal media decoding`() {
        val root = temp.newFolder()
        PcmTape(File(root, "me.pcm")).append(shortArrayOf(1234))
        assertNull(retainedChannels(root, CaptureTier.PLAYBACK))
        File(root, "them.pcm").writeBytes(byteArrayOf(1, 2, 3))
        assertNull(retainedChannels(root, CaptureTier.PLAYBACK))
    }

    @Test fun `suppressed on device replay retains a distinct raw remote channel and seeks exactly`() {
        val root = temp.newFolder()
        PcmTape(File(root, "me.pcm")).append(shortArrayOf(1024, 768))
        PcmTape(File(root, "them.pcm")).append(shortArrayOf(-1024, -768))
        val original = File(root, "meeting.m4a").apply { writeText("archive") }
        val copies = AudioCopies(original)
        copies.publish { it.append(shortArrayOf(512, -1024, 384, -768), 2) }
        val before = requireNotNull(retainedChannels(root, CaptureTier.PLAYBACK))
        assertEquals(768 / 32768f, before.getValue(Stream.ME).read(1, 1).single())
        copies.recordSettings(communicationEffects = false, noiseSuppression = true)
        val after = requireNotNull(retainedChannels(root, CaptureTier.PLAYBACK))
        assertEquals(2L, after.getValue(Stream.ME).sampleCount)
        assertEquals(384 / 32768f, after.getValue(Stream.ME).read(1, 2).single())
        assertEquals(-768 / 32768f, after.getValue(Stream.THEM).read(1, 1).single())
        requireNotNull(copies.versions().cleaned).writeText("truncated")
        val recovery = requireNotNull(retainedChannels(root, CaptureTier.PLAYBACK))
        assertEquals(768 / 32768f, recovery.getValue(Stream.ME).read(1, 1).single())
    }

    @Test fun `explicit reruns use exactly the chosen microphone while keeping the remote separate`() {
        val root = temp.newFolder()
        val copies = AudioCopies(File(root, "meeting.m4a").apply { writeText("archive") })
        copies.recordSettings(communicationEffects = false, noiseSuppression = true)
        PcmTape(File(root, "me.pcm")).append(shortArrayOf(256, 1024))
        PcmTape(File(root, "them.pcm")).append(shortArrayOf(64, -512))
        copies.publish { it.append(shortArrayOf(128, 64, 512, -512), 2) }
        copies.publish(version = AudioVersion.ENHANCED) { it.append(shortArrayOf(32, 64, 128, -512), 2) }
        for ((version, expected) in listOf(AudioVersion.ORIGINAL to 1024, AudioVersion.CLEANED to 512,
            AudioVersion.ENHANCED to 128)) {
            val channels = requireNotNull(retainedChannels(root, CaptureTier.PLAYBACK, version = version))
            assertEquals(expected / 32768f, channels.getValue(Stream.ME).read(1, 1).single())
            assertEquals(-512 / 32768f, channels.getValue(Stream.THEM).read(1, 1).single())
        }
        requireNotNull(copies.versions().enhanced).writeText("truncated")
        assertThrows(IllegalStateException::class.java) {
            retainedChannels(root, CaptureTier.PLAYBACK, version = AudioVersion.ENHANCED)
        }
        assertEquals(AudioVersion.CLEANED, copies.versions().preferred)
    }

    @Test fun `processed mono imports never become the microphone by selecting a different version`() {
        val root = temp.newFolder()
        val copies = AudioCopies(File(root, "meeting.m4a").apply { writeText("archive") })
        copies.publish { it.append(shortArrayOf(111), 1) }
        copies.publish(version = AudioVersion.ENHANCED) { it.append(shortArrayOf(55), 1) }
        assertNull(retainedChannels(root, CaptureTier.MIC_ONLY, version = AudioVersion.ORIGINAL))
        for (version in listOf(AudioVersion.CLEANED, AudioVersion.ENHANCED)) {
            val channels = requireNotNull(retainedChannels(root, CaptureTier.MIC_ONLY, version = version))
            assertEquals(setOf(Stream.THEM), channels.keys)
        }
    }

    @Test fun `explicit mono recording reruns retain the same microphone role as capture`() {
        val root = temp.newFolder()
        val copies = AudioCopies(File(root, "meeting.m4a").apply { writeText("archive") })
        copies.recordSettings(false, false)
        PcmTape(File(root, "me.pcm")).append(shortArrayOf(256))
        copies.publish(version = AudioVersion.ENHANCED) { it.append(shortArrayOf(32), 1) }
        for ((version, sample) in listOf(AudioVersion.ORIGINAL to 256, AudioVersion.ENHANCED to 32)) {
            val channels = requireNotNull(retainedChannels(root, CaptureTier.MIC_ONLY, version = version))
            assertEquals(setOf(Stream.ME), channels.keys)
            assertEquals(sample / 32768f, channels.getValue(Stream.ME).read(0, 1).single())
        }
    }

    @Test fun `automatic mono cleanup stays a microphone stream on local replay`() {
        val root = temp.newFolder()
        val copies = AudioCopies(File(root, "meeting.m4a").apply { writeText("archive") })
        copies.recordSettings(communicationEffects = false, noiseSuppression = true)
        copies.publish { it.append(shortArrayOf(-256, 512), 1) }
        val sources = requireNotNull(retainedChannels(root, CaptureTier.MIC_ONLY))
        assertEquals(listOf(Stream.ME), sources.keys.toList())
        assertEquals(512 / 32768f, sources.getValue(Stream.ME).read(1, 1).single())
    }

    @Test fun `routed speech keeps a half second reply at stop on either input but not one block clicks`() {
        for (stream in listOf(Stream.ME, Stream.THEM)) {
            fun captured(size: Int, routed: Boolean): Boolean {
                val vad = VadSegmenter("meeting", stream, { true },
                    minSpeechSamples = minimumVoicedSamples(routed))
                val samples = FloatArray(size) { (it % 101 - 50) / 250f }
                return (vad.accept(samples) + vad.finish()).any { it is VadSegmentEvent.End }
            }
            assertTrue(captured(8_000, routed = true))
            assertFalse(captured(VadSegmenter.CHUNK_SAMPLES, routed = true))
            assertFalse(captured(8_000, routed = false))
            assertTrue(captured(16_000, routed = false))
        }
    }
}
