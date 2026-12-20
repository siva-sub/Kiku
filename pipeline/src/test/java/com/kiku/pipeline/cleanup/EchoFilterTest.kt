package com.kiku.pipeline.cleanup

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.speaker.OwnerMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `invisible playback cannot remove the only readable copy even when raw words match`() {
        val remote = utterance("r", Stream.THEM, "the renewal is forty seats", 10_000)
        val mic = utterance("m", Stream.ME, remote.text, 10_250)
        for (missing in listOf(remote.copy(hiddenByUser = true), remote.copy(cleaned = " "))) {
            assertEquals(null, filter.match(mic, missing, null))
            assertEquals(mic, filter.markDropped(mic, listOf(missing), null))
        }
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
    fun `common replies need more than a lexical match to be discarded`() {
        for (reply in listOf("All right", "Thank you", "Absolutely")) {
            val remote = utterance("r", Stream.THEM, reply, 5_000)
            val mic = utterance("m", Stream.ME, reply, 5_100)
            assertEquals(mic, filter.markDropped(mic, listOf(remote), null))
            assertEquals(null, filter.match(mic, remote.copy(text = "$reply for your time"), null))
        }
    }

    @Test
    fun `a short phrase requires more than a momentary overlap or a fragment of a longer turn`() {
        val remote = utterance("r", Stream.THEM, "What about Friday", 5_000)
        val mic = utterance("m", Stream.ME, remote.text, 6_950)
        assertEquals(null, filter.match(mic, remote, null))
        assertEquals(null, filter.match(mic.copy(startMs = 3_050, endMs = 5_050), remote, null))
        val longer = remote.copy(text = "What about Friday or should we reschedule for next week")
        assertEquals(null, filter.match(mic.copy(startMs = 5_100, endMs = 6_000), longer, null))
    }

    @Test
    fun `a full room sentence cannot be a delayed copy of playback that started as it ended`() {
        val mic = utterance("m", Stream.ME, "We should renew the plan today", 5_000)
        for (start in listOf(6_950L, 7_000L)) {
            val remote = utterance("r", Stream.THEM, mic.text, start)
            assertEquals(null, filter.match(mic, remote, null))
        }
    }

    @Test
    fun `a missing negation is not recognition drift even in a long overlapping sentence`() {
        val mic = utterance("m", Stream.ME, "We can renew the enterprise plan today", 5_100)
        for (negative in listOf("can not", "can’t", "can never")) {
            val remote = utterance("r", Stream.THEM, mic.text.replace("can", negative), 5_000)
            assertEquals(negative, null, filter.match(mic, remote, null))
        }
    }

    @Test
    fun `a missing quantity or changed sign is not an echo`() {
        val remote = utterance("r", Stream.THEM, "The projected change is -15 percent this month", 5_000)
        for (replacement in listOf("15", "")) {
            val mic = utterance("m", Stream.ME, remote.text.replace("-15", replacement), 5_100)
            assertEquals(null, filter.match(mic, remote, null))
            assertFalse(EchoFilter.confirmsCopy(mic.text, mic.startMs, mic.endMs, remote))
        }
    }

    @Test
    fun `a short contrary reply cannot be dropped as a partial word match`() {
        val remote = utterance("r", Stream.THEM, "We should not renew", 5_000)
        val mic = utterance("m", Stream.ME, "We should renew", 5_100)
        assertEquals(null, filter.match(mic, remote, null))
    }

    @Test
    fun `even a waveform match cannot explain changed numbers or a stray reply in the reference`() {
        val remote = utterance("r", Stream.THEM, "Please renew 50 subscriptions", 5_000)
        assertFalse(EchoFilter.confirmsCopy("Please renew 15 subscriptions", 5_100, 6_800, remote))
        val longer = remote.copy(text = "I can call you next week if that works")
        assertFalse(EchoFilter.confirmsCopy("Next week", 5_100, 5_700, longer))
    }

    @Test
    fun `a full unspaced sentence is still strong lexical evidence`() {
        val remote = utterance("r", Stream.THEM, "我们需要重新安排会议", 5_000)
        val mic = utterance("m", Stream.ME, remote.text, 5_100)
        assertTrue(filter.decide(mic, listOf(remote), null) is EchoFilter.Decision.Drop)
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

    @Test
    fun `playback words inside a longer local reply do not erase the reply`() {
        val remote = utterance("r", Stream.THEM, "next month", 5_000)
        val mic = utterance("m", Stream.ME, "no we cannot move it to next month", 5_100)
        assertEquals(null, filter.match(mic, remote, null))
    }

    @Test
    fun `a local correction with a single extra word survives high lexical overlap`() {
        val remote = utterance("r", Stream.THEM, "we can renew the plan today", 5_000)
        val mic = utterance("m", Stream.ME, "we can not renew the plan today", 5_100)
        assertEquals(null, filter.match(mic, remote, null))
    }

    @Test
    fun `the same words in a different order can be a different room statement`() {
        val remote = utterance("r", Stream.THEM, "Paris beat London", 5_000)
        val mic = utterance("m", Stream.ME, "London beat Paris", 5_100)
        assertEquals(null, filter.match(mic, remote, null))
    }

    @Test
    fun `a partial echo missing an internal word still matches in order`() {
        val remote = utterance("r", Stream.THEM, "we should renew the enterprise plan", 5_000)
        val mic = utterance("m", Stream.ME, "we should renew the plan", 5_100)
        assertTrue(filter.decide(mic, listOf(remote), null) is EchoFilter.Decision.Drop)
    }

    @Test
    fun `an earlier response is not playback leakage from several seconds later`() {
        val remote = utterance("r", Stream.THEM, "not yet", 10_000)
        val mic = utterance("m", Stream.ME, "not yet", 5_000)
        assertEquals(null, filter.match(mic, remote, null))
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
