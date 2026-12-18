package com.kiku.app.controller

import com.kiku.app.controller.LiveFinalCoverage146.Evidence
import com.kiku.core.IndexedRawWordTiming
import com.kiku.core.PartialRawWordTimings
import com.kiku.core.RawWordTiming
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.SpeechSpan
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class LiveFinalCoverage146Test {
    @Test
    fun `empty output leaves the live transcript untouched`() {
        assertEquals(emptyList<Utterance>(), writes(listOf(line("live")), emptyList()))
    }

    @Test
    fun `raw blank or cleaned blank output cannot replace the actual span`() {
        val live = line("span")
        for (unusable in listOf(live.copy(text = " ", cleaned = "invented"), live.copy(text = "um", cleaned = ""))) {
            assertEquals(emptyList<Utterance>(), writes(listOf(live), listOf(unusable), mapOf(live.id to Evidence.SPAN)))
        }
    }

    @Test
    fun `full same-stream union supersedes only after the final writes and keeps live audit data`() {
        val live = line("live").copy(rawWordTimings = listOf(RawWordTiming("raw", 1_600, 4_800)))
        val later = line("later", 600, 1_300)
        val earlier = line("earlier", 0, 600)
        val written = writes(listOf(live), listOf(later, earlier))
        assertEquals(listOf(later, earlier), written.take(2))
        assertEquals(live.copy(droppedReason = "superseded by the accurate pass"), written.last())
        assertEquals(3, written.size)
    }

    @Test
    fun `short clips gaps and opposite-stream material cannot complete coverage`() {
        val live = line("live")
        val candidates = listOf(
            line("last", 601, 1_200),
            line("first", 0, 600),
            line("overlap", 200, 500),
            line("playback", 0, 1_200, Stream.THEM)
        )
        assertEquals(candidates, writes(listOf(live), candidates))
        assertEquals(listOf(candidates[1]), writes(listOf(live), listOf(candidates[1])))
        assertEquals(listOf(candidates[3]), writes(listOf(live), listOf(candidates[3])))
    }

    @Test
    fun `oversized cross-window bounds and unverified window text are not timed coverage`() {
        val live = line("live", 500, 1_300)
        val spans = listOf(span("a", 0, 600), span("b", 1_300, 2_000))
        val crossWindow = line("cross", 300, 1_800)
        val windowOnly = line("window", 0, 600)
        val timed = line("verified", 20, 550)
        val final = listOf(crossWindow, windowOnly, timed)
        val batch = LiveFinalCoverage146.timedBatch(final, spans, setOf(windowOnly.id))
        assertEquals(mapOf(timed.id to Evidence.TIMED), batch.evidence)
        assertEquals(final, writes(listOf(live), batch.lines, batch.evidence))
    }

    @Test
    fun `disabling playback supersession keeps its live text and leaves mic evidence unchanged`() {
        val liveMic = line("live-mic")
        val livePlayback = line("live-playback", stream = Stream.THEM)
        val mic = line("mic", 0, 1_200).copy(rawWordTimings = listOf(RawWordTiming("mic", 0, 19_200)))
        val playback = line("playback", 0, 1_200, Stream.THEM).copy(
            rawWordTimings = listOf(RawWordTiming("playback", 0, 19_200)))
        val colliding = playback.copy(id = livePlayback.id)
        val spans = listOf(span("mic-window", 0, 1_200), span("playback-window", 0, 1_200).copy(stream = Stream.THEM))
        val live = listOf(liveMic, livePlayback)
        val final = listOf(mic, playback, colliding)

        val default = LiveFinalCoverage146.timedBatch(final, spans, emptySet())
        assertEquals(setOf(mic.id, playback.id, colliding.id), default.evidence.keys)
        assertEquals(listOf(liveMic.id, livePlayback.id), writes(live, default.lines, default.evidence).drop(2).map { it.id })

        val batch = LiveFinalCoverage146.timedBatch(final, spans, emptySet(), allowPlaybackSupersession = false)
        assertEquals(final, batch.lines)
        assertEquals(mapOf(mic.id to Evidence.TIMED), batch.evidence)
        assertEquals(listOf(mic, playback, liveMic.copy(droppedReason = "superseded by the accurate pass")),
            writes(live, batch.lines, batch.evidence))
    }

    @Test
    fun `timed raw fallback keeps a new line but cannot supersede live text`() {
        val live = line("live")
        val rawOnly = line("new", 0, 1_200).copy(text = "um", cleaned = "")
        val colliding = rawOnly.copy(id = live.id)
        val batch = LiveFinalCoverage146.timedBatch(listOf(rawOnly, colliding), listOf(span("window", 0, 1_200)), emptySet())
        val written = writes(listOf(live), batch.lines, batch.evidence)
        assertEquals(listOf(rawOnly.copy(cleaned = null)), written)
        assertEquals(rawOnly.text, written.single().displayText)
    }

    @Test
    fun `raw remote window and partial word times cannot authorize live replacement`() {
        val live = line("live-them", 100, 1_000, Stream.THEM)
        val raw = line("raw-them", 0, 1_200, Stream.THEM).copy(
            text = "one — two unaligned words",
            partialRawWordTimings = PartialRawWordTimings(4, listOf(IndexedRawWordTiming(0, RawWordTiming("one", 16, 64))))
        )
        val remote = span("remote-window", 0, 1_200).copy(stream = Stream.THEM)
        val batch = LiveFinalCoverage146.timedBatch(listOf(raw), listOf(remote), emptySet())
        assertEquals(emptyMap<String, Evidence>(), batch.evidence)
        assertEquals(listOf(raw), writes(listOf(live), batch.lines, batch.evidence))
        assertEquals(listOf(raw), writes(listOf(live), batch.lines, mapOf(raw.id to Evidence.TIMED)))
        assertEquals(emptyList<Utterance>(), writes(listOf(live), listOf(raw.copy(id = live.id)), mapOf(live.id to Evidence.SPAN)))
    }

    @Test
    fun `a successful actual span replacement uses its original key without a drop marker`() {
        val live = line("span")
        val improved = live.copy(text = "better output", startMs = 300, endMs = 500)
        assertEquals(listOf(improved), writes(listOf(live), listOf(improved), mapOf(live.id to Evidence.SPAN)))
    }

    @Test
    fun `matching text identifiers do not prove matching spans`() {
        val live = line("span")
        val candidate = live.copy(text = "different output", startMs = 300, endMs = 500)
        assertEquals(emptyList<Utterance>(), writes(listOf(live), listOf(candidate)))
        val wrongStream = candidate.copy(stream = Stream.THEM)
        assertEquals(emptyList<Utterance>(), writes(listOf(live), listOf(wrongStream), mapOf(live.id to Evidence.SPAN)))
    }

    @Test
    fun `an echo-marked final does not replace or supply coverage and old dropped records are immutable`() {
        val live = line("live")
        val alreadyDropped = line("old-drop").copy(droppedReason = "echo from live pass")
        val replaceByEcho = live.copy(text = "other text", droppedReason = "echo from final pass")
        val ownEcho = line("new-echo", 0, 1_200).copy(droppedReason = "echo from final pass")
        val replaceOldDrop = alreadyDropped.copy(text = "new raw", droppedReason = null)
        val evidence = mapOf(live.id to Evidence.SPAN, ownEcho.id to Evidence.TIMED, alreadyDropped.id to Evidence.SPAN)
        assertEquals(listOf(ownEcho), writes(listOf(live, alreadyDropped), listOf(replaceByEcho, ownEcho, replaceOldDrop), evidence))
        val verified = line("verified", 0, 1_200)
        assertEquals(listOf(verified), writes(listOf(alreadyDropped), listOf(verified)))
    }

    @Test
    fun `a failed final append aborts before any supersession markers even if earlier data covered the live line`() {
        val live = line("live")
        val full = line("full", 0, 1_200)
        val fails = line("fail", 1_300, 2_000)
        val attempts = mutableListOf<Utterance>()
        assertThrows(IllegalStateException::class.java) {
            LiveFinalCoverage146.persist(mapOf(live.id to live), listOf(full, fails), mapOf(full.id to Evidence.TIMED)) {
                attempts += it
                it != fails
            }
        }
        assertEquals(listOf(full, fails), attempts)
    }

    @Test
    fun `cancellation is propagated without writing a supersession marker`() {
        val live = line("live")
        val full = line("full", 0, 1_200)
        val cancelled = CancellationException("cancelled")
        val attempts = mutableListOf<Utterance>()
        val failure = assertThrows(CancellationException::class.java) {
            LiveFinalCoverage146.persist(mapOf(live.id to live), listOf(full), mapOf(full.id to Evidence.TIMED)) {
                attempts += it
                throw cancelled
            }
        }
        assertSame(cancelled, failure)
        assertEquals(listOf(full), attempts)
    }

    @Test
    fun `competing final records with one key cannot supply ambiguous coverage`() {
        val live = line("live")
        val full = line("final", 0, 1_200)
        assertEquals(emptyList<Utterance>(), writes(listOf(live), listOf(full, full.copy(stream = Stream.THEM))))
    }

    private fun writes(
        live: List<Utterance>,
        final: List<Utterance>,
        evidence: Map<String, Evidence> = final.associate { it.id to Evidence.TIMED }
    ): List<Utterance> = buildList {
        LiveFinalCoverage146.persist(live.associateBy { it.id }, final, evidence) { add(it) }
    }

    private fun line(id: String, start: Long = 100, end: Long = 1_000, stream: Stream = Stream.ME) =
        Utterance(id, "session", stream, SpeakerLabel.Unknown, "raw $id", startMs = start, endMs = end)

    private fun span(id: String, start: Long, end: Long) =
        SpeechSpan(id, Stream.ME, start * 16, end * 16, ((end - start) * 16).toInt())
}
