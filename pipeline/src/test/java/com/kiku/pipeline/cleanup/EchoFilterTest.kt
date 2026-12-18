package com.kiku.pipeline.cleanup

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.speaker.OwnerMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0018/0026: echo is text + timing, and a different voice is a real second speaker rather than echo. */
class EchoFilterTest {

    private val filter = EchoFilter()

    @Test
    fun `a matching mic line just after the remote line is echo`() {
        val remote = utterance("r1", Stream.THEM, "we should renew the enterprise plan", 10_000)
        val mic = utterance("m1", Stream.ME, "we should renew the enterprise plan", 10_400)

        val decision = filter.decide(mic, listOf(remote), OwnerMatch.Owner(0.91))
        assertTrue(decision is EchoFilter.Decision.Drop)
        val drop = decision as EchoFilter.Decision.Drop
        assertEquals("r1", drop.echo.remoteUtteranceId)
        assertTrue(drop.echo.reason.contains("echo"))
    }

    @Test
    fun `a different voice saying the same words is not echo`() {
        val remote = utterance("r1", Stream.THEM, "we should renew the enterprise plan", 10_000)
        val mic = utterance("m1", Stream.ME, "we should renew the enterprise plan", 10_400)

        val decision = filter.decide(mic, listOf(remote), OwnerMatch.NotOwner(0.12))
        assertTrue(decision is EchoFilter.Decision.NotEcho)
    }

    @Test
    fun `an uncertain owner is not evidence of echo`() {
        val remote = utterance("r1", Stream.THEM, "we should renew the enterprise plan", 10_000)
        val mic = utterance("m1", Stream.ME, "we should renew the enterprise plan", 10_400)

        val decision = filter.decide(mic, listOf(remote), OwnerMatch.Uncertain(0.55))
        assertTrue(decision is EchoFilter.Decision.NotEcho)
    }

    @Test
    fun `without a voiceprint text and timing still count as evidence`() {
        val remote = utterance("r1", Stream.THEM, "the renewal is forty seats", 10_000)
        val mic = utterance("m1", Stream.ME, "the renewal is forty seats", 10_250)

        val decision = filter.decide(mic, listOf(remote), micOwner = null)
        assertTrue(decision is EchoFilter.Decision.Drop)
        assertTrue((decision as EchoFilter.Decision.Drop).echo.reason.contains("no owner print"))
    }

    @Test
    fun `a line outside the window is not echo`() {
        val remote = utterance("r1", Stream.THEM, "the renewal is forty seats", 10_000)
        val mic = utterance("m1", Stream.ME, "the renewal is forty seats", 30_000)

        assertTrue(filter.decide(mic, listOf(remote), OwnerMatch.Owner(0.9)) is EchoFilter.Decision.NotEcho)
    }

    @Test
    fun `a short overlap is not enough evidence`() {
        val remote = utterance("r1", Stream.THEM, "yes", 10_000)
        val mic = utterance("m1", Stream.ME, "yes", 10_100)

        assertTrue(filter.decide(mic, listOf(remote), OwnerMatch.Owner(0.9)) is EchoFilter.Decision.NotEcho)
    }

    @Test
    fun `containment catches a partial echo that Jaccard misses`() {
        val remote = utterance("r1", Stream.THEM, "we should renew the enterprise plan this quarter", 10_000)
        val mic = utterance("m1", Stream.ME, "renew the enterprise plan this quarter", 10_500)

        assertTrue(filter.decide(mic, listOf(remote), OwnerMatch.Owner(0.9)) is EchoFilter.Decision.Drop)
    }

    @Test
    fun `marking a drop records the reason on the utterance`() {
        val remote = utterance("r1", Stream.THEM, "the renewal is forty seats", 10_000)
        val mic = utterance("m1", Stream.ME, "the renewal is forty seats", 10_200)

        val dropped = filter.markDropped(mic, listOf(remote), OwnerMatch.Owner(0.9))
        assertTrue(dropped.droppedReason?.contains("echo") == true)
        assertEquals(mic.text, dropped.text)
    }

    private fun utterance(id: String, stream: Stream, text: String, startMs: Long): Utterance = Utterance(
        id = id,
        sessionId = "s1",
        stream = stream,
        speaker = if (stream == Stream.ME) SpeakerLabel.You else SpeakerLabel.Them,
        text = text,
        cleanupStatus = CleanupStatus.PENDING,
        startMs = startMs,
        endMs = startMs + 2_000
    )
}

class EchoOrderTest {
    private fun line(stream: com.kiku.core.Stream, text: String, start: Long, id: String) =
        com.kiku.core.Utterance(
            id = id, sessionId = "s", stream = stream,
            speaker = if (stream == com.kiku.core.Stream.THEM) com.kiku.core.SpeakerLabel.Remote(1)
            else com.kiku.core.SpeakerLabel.MicrophoneOther,
            text = text, startMs = start, endMs = start + 1_000
        )

    @Test
    fun `a mic echo is detected when the playback line arrives later`() {
        val filter = com.kiku.pipeline.cleanup.EchoFilter()
        val mic = line(com.kiku.core.Stream.ME, "Maya said hi", 5_000, "mic")
        val remote = line(com.kiku.core.Stream.THEM, "Maya said hi", 5_400, "them")
        val match = filter.match(mic, remote, null)
        org.junit.Assert.assertNotNull("short late echo must match", match)
    }

    @Test
    fun `a different short line is not an echo`() {
        val filter = com.kiku.pipeline.cleanup.EchoFilter()
        val mic = line(com.kiku.core.Stream.ME, "Maya said hi", 5_000, "mic")
        val remote = line(com.kiku.core.Stream.THEM, "Please continue", 5_400, "them")
        org.junit.Assert.assertNull(filter.match(mic, remote, null))
    }
}

class EchoNoOwnerTest {
    private fun line(stream: com.kiku.core.Stream, text: String, start: Long, id: String) =
        com.kiku.core.Utterance(id, "s", stream,
            if (stream == com.kiku.core.Stream.THEM) com.kiku.core.SpeakerLabel.Remote(1)
            else com.kiku.core.SpeakerLabel.MicrophoneOther,
            text, startMs = start, endMs = start + 1_500)

    @Test
    fun `no owner print still drops an exact short echo`() {
        val filter = com.kiku.pipeline.cleanup.EchoFilter()
        val mic = line(com.kiku.core.Stream.ME, "A. History of costume.", 8_000, "mic")
        val remote = line(com.kiku.core.Stream.THEM, "A history of costume.", 8_100, "them")
        org.junit.Assert.assertNotNull(filter.match(mic, remote, null))
    }
}

class EchoLatencyTest {
    private fun line(stream: com.kiku.core.Stream, text: String, start: Long, id: String) =
        com.kiku.core.Utterance(id, "s", stream,
            if (stream == com.kiku.core.Stream.THEM) com.kiku.core.SpeakerLabel.Remote(1)
            else com.kiku.core.SpeakerLabel.MicrophoneOther,
            text, startMs = start, endMs = start + 1_500)

    @Test
    fun `a delayed mic echo with ASR wording drift still matches`() {
        val filter = com.kiku.pipeline.cleanup.EchoFilter()
        val mic = line(com.kiku.core.Stream.ME,
            "He was written a delightful part for her and she's quite inexpressible.", 20_000, "mic")
        val remote = line(com.kiku.core.Stream.THEM,
            "He was written a delightful part for her and she's quite inexpressible.", 15_000, "them")
        org.junit.Assert.assertNotNull(filter.match(mic, remote, null))
    }
}
