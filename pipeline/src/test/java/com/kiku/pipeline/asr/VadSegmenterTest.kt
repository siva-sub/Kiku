package com.kiku.pipeline.asr

import com.kiku.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The segment contract ADR-0004 depends on: VAD decides where an utterance begins and ends, both passes see
 * exactly those spans, and a long continuous monologue is cut at a bounded length rather than growing without
 * limit.
 *
 * The tests feed constant non-zero chunks and a scripted classifier, because the logic under test is the
 * boundary state machine — not Silero itself. Silero is exercised by the instrumented inference test.
 */
class VadSegmenterTest {

    private val chunk = VadSegmenter.CHUNK_SAMPLES

    private fun samples(size: Int, value: Float = 0.1f): FloatArray = FloatArray(size) { value }

    @Test
    fun `silence produces no segment`() {
        val classifier = ScriptedClassifier()
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        repeat(10) { classifier.silent(it) }
        val events = mutableListOf<VadSegmentEvent>()
        repeat(10) { events += segmenter.accept(samples(chunk)) }
        events += segmenter.finish()
        assertEquals(emptyList<VadSegmentEvent>(), events)
    }

    @Test
    fun `a segment shorter than one second of voiced audio is discarded`() {
        val classifier = ScriptedClassifier()
        // Two silent chunks become the preroll, then three voiced chunks are 0.768 s of speech. Including the
        // 0.512 s preroll the span exceeds one second, which is exactly the trap this test exists for.
        repeat(2) { classifier.silent(it) }
        repeat(3) { classifier.speech(2 + it) }
        repeat(3) { classifier.silent(5 + it) }

        val segmenter = VadSegmenter("s1", Stream.THEM, classifier, silenceTimeoutMs = 256)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(8) { events += segmenter.accept(samples(chunk)) }
        events += segmenter.finish()

        assertTrue(
            "expected a Discarded event, got $events",
            events.any { it is VadSegmentEvent.Discarded }
        )
        assertTrue("no span may be accepted", events.none { it is VadSegmentEvent.End })
    }

    @Test
    fun `two chunks of preroll are prepended to the segment`() {
        val classifier = ScriptedClassifier()
        repeat(5) { classifier.silent(it) }
        repeat(5) { classifier.speech(5 + it) }
        repeat(3) { classifier.silent(10 + it) }

        val segmenter = VadSegmenter("s1", Stream.THEM, classifier, silenceTimeoutMs = 256)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(13) { events += segmenter.accept(samples(chunk)) }

        val start = events.filterIsInstance<VadSegmentEvent.Start>().single()
        // Chunks 3 and 4 are the preroll; chunk 5 triggers the start. The span's start is chunk 3's first
        // sample, and the initial audio carries all three chunks.
        assertEquals(3L * chunk, start.startSample)
        assertEquals(3 * chunk, start.samples.size)
        val end = events.filterIsInstance<VadSegmentEvent.End>().single()
        assertEquals(3L * chunk, end.span.startSample)
        // The span ends at the last voiced chunk (10 * chunk); the chunk where silence was confirmed is not
        // claimed as speech.
        assertEquals(10L * chunk, end.span.endSample)
        assertEquals(5 * chunk, end.span.voicedSamples)
    }

    @Test
    fun `segment ids are derived from session stream and start sample`() {
        val classifier = ScriptedClassifier()
        repeat(2) { classifier.silent(it) }
        repeat(5) { classifier.speech(2 + it) }
        repeat(2) { classifier.silent(7 + it) }

        val segmenter = VadSegmenter("session-42", Stream.ME, classifier, silenceTimeoutMs = 256)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(9) { events += segmenter.accept(samples(chunk)) }
        val end = events.filterIsInstance<VadSegmentEvent.End>().single()

        assertEquals("session-42/me/0", end.span.id)
        assertEquals("session-42/me/0", VadSegmenter.spanId("session-42", Stream.ME, 0))
    }

    @Test
    fun `continuous speech is force-finalised at twelve seconds and continues from that sample`() {
        val classifier = ScriptedClassifier()
        repeat(96) { classifier.speech(it) } // 24.576 s
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(96) { events += segmenter.accept(samples(chunk)) }
        events += segmenter.finish()

        val ends = events.filterIsInstance<VadSegmentEvent.End>()
        assertEquals("two full spans and a continuous final tail", 3, ends.size)
        assertEquals(0L, ends[0].span.startSample)
        assertEquals(12L * VadSegmenter.SAMPLE_RATE_HZ, ends[0].span.endSample)
        assertEquals(12L * VadSegmenter.SAMPLE_RATE_HZ, ends[1].span.startSample)
        assertEquals(24L * VadSegmenter.SAMPLE_RATE_HZ, ends[1].span.endSample)
        assertEquals(24L * VadSegmenter.SAMPLE_RATE_HZ, ends[2].span.startSample)
        assertEquals(96L * chunk, ends[2].span.endSample)
        assertEquals(96 * chunk - 24 * VadSegmenter.SAMPLE_RATE_HZ, ends[2].span.voicedSamples)
        assertTrue(events.none { it is VadSegmentEvent.Discarded })
        // Exactly 12 s is not a chunk boundary (192000 / 4096 = 46.875), so the split is mid-chunk and the
        // remainder must reach the next segment rather than disappear.
        val starts = events.filterIsInstance<VadSegmentEvent.Start>()
        assertEquals(3, starts.size)
        assertEquals(12L * VadSegmenter.SAMPLE_RATE_HZ, starts[1].startSample)
        assertEquals(512, starts[1].samples.size)
        assertEquals(24L * VadSegmenter.SAMPLE_RATE_HZ, starts[2].startSample)
        assertEquals(1_024, starts[2].samples.size)
    }


    @Test
    fun `exact chunk cap finalizes immediately and a partial EOF stays on real clock`() {
        val s = VadSegmenter("cap", Stream.ME, VadChunkClassifier { true }, maxSegmentSamples = 4 * chunk)
        val start = 123L
        assertTrue(s.accept(samples(4 * chunk - 13), start).none { it is VadSegmentEvent.End })
        val first = s.accept(samples(13), start + 4 * chunk - 13).filterIsInstance<VadSegmentEvent.End>().single().span
        assertEquals(start + 4 * chunk, first.endSample)
        assertTrue(s.accept(samples(17), first.endSample).isEmpty())
        val second = s.finish()
        val tail = second.filterIsInstance<VadSegmentEvent.End>().single().span
        val audio = second.filterIsInstance<VadSegmentEvent.Start>().single().samples
        assertEquals(first.endSample, tail.startSample)
        assertEquals(first.endSample + 17, tail.endSample)
        assertEquals(17, tail.voicedSamples)
        assertEquals(17, audio.size)
        assertTrue(s.finish().isEmpty())
    }

    @Test
    fun `a negative chunk or a new capture cannot inherit qualification`() {
        val cap = 4 * chunk
        for (breakWithSilence in listOf(true, false)) {
            val c = ScriptedClassifier()
            repeat(4) { c.speech(it) }
            c.speech(if (breakWithSilence) 5 else 4)
            val s = VadSegmenter("break", Stream.THEM, c, maxSegmentSamples = cap)
            val end = s.accept(samples(cap)).filterIsInstance<VadSegmentEvent.End>().single().span
            val offset = if (breakWithSilence) {
                assertTrue(s.accept(samples(chunk), end.endSample).isEmpty())
                end.endSample + chunk
            } else {
                assertTrue(s.finish().isEmpty())
                end.endSample
            }
            s.accept(samples(1024), offset)
            val result = s.finish()
            assertEquals(offset + 1024, result.filterIsInstance<VadSegmentEvent.Discarded>().single().endSample)
            assertTrue(result.none { it is VadSegmentEvent.End })
        }
    }

    @Test
    fun `a forced cap with too little voiced input does not qualify a new tail`() {
        val c = ScriptedClassifier()
        repeat(4) { c.silent(it) }
        c.speech(4)
        c.speech(5)
        val cap = 2 * chunk + 3072 // Initial preroll is trimmed; only 4096 samples at this cap are voiced.
        val s = VadSegmenter("uncertain", Stream.ME, c, minSpeechSamples = 5120, maxSegmentSamples = cap)
        val out = s.accept(samples(5 * chunk + 53)) + s.finish()
        assertTrue(out.none { it is VadSegmentEvent.End })
        val spans = out.filterIsInstance<VadSegmentEvent.Discarded>()
        assertEquals(2, spans.size)
        assertEquals(cap.toLong(), spans[0].endSample - spans[0].startSample)
        assertEquals(spans[0].endSample, spans[1].startSample)
        assertEquals(53L, spans[1].endSample - spans[1].startSample)
    }

    @Test
    fun `preroll never stitches silence from both sides of a closed utterance`() {
        val c = ScriptedClassifier()
        for (i in listOf(1, 2, 3, 4, 6, 7, 8, 9)) c.speech(i)
        val s = VadSegmenter("pre", Stream.ME, c, silenceTimeoutMs = 256)
        val events = (0..10).flatMap { s.accept(samples(chunk, it.toFloat()), it.toLong() * chunk) } + s.finish()
        val starts = events.filterIsInstance<VadSegmentEvent.Start>()
        assertEquals(2, starts.size)
        assertEquals(5L * chunk, starts[1].startSample)
        assertEquals(2 * chunk, starts[1].samples.size)
        assertTrue(starts[1].samples.take(chunk).all { it == 5f })
        assertTrue(starts[1].samples.drop(chunk).all { it == 6f })
    }

    @Test
    fun `a cap inside a quiet block keeps that whole preroll for a half second interruption at stop`() {
        val c = ScriptedClassifier()
        repeat(46) { c.speech(it) }
        c.silent(46) // The 12 s cap cuts through the quiet block just before a new onset.
        c.speech(47)
        c.speech(48)
        val vad = VadSegmenter("s", Stream.ME, c, minSpeechSamples = 8_000, silenceTimeoutMs = 512)
        val pause = samples(chunk, -0.1f)
        val reply = samples(8_000, 0.3f)
        val base = 73L
        val events = vad.accept(samples(46 * chunk) + pause + reply, base) + vad.finish()
        val spans = events.filterIsInstance<VadSegmentEvent.End>().map { it.span }
        val boundary = base + 46L * chunk
        assertEquals(listOf(base until boundary, boundary until boundary + chunk + reply.size),
            spans.map { it.sampleRange() })
        assertEquals(reply.size, spans.last().voicedSamples)
        val start = events.filterIsInstance<VadSegmentEvent.Start>().last()
        assertTrue(start.samples.contentEquals(pause + reply.copyOf(chunk)))
        assertEquals(chunk, start.voicedTail)
    }

    @Test
    fun `a resumed syllable after a short pause stays whole at the forced cap even when stop is immediate`() {
        val c = ScriptedClassifier()
        repeat(45) { c.speech(it) }
        c.silent(45)
        c.speech(46)
        val vad = VadSegmenter("pause", Stream.ME, c, minSpeechSamples = 8_000, silenceTimeoutMs = 512)
        val pause = samples(chunk, -0.02f)
        val onset = FloatArray(chunk) { (it + 1) / 8192f }
        val start = 107L
        val cut = start + 45L * chunk
        val events = vad.accept(samples(45 * chunk) + pause + onset, start) + vad.finish()
        val spans = events.filterIsInstance<VadSegmentEvent.End>().map { it.span }
        assertEquals(listOf(start until cut, cut until (cut + 2 * chunk)), spans.map { it.sampleRange() })
        assertEquals(chunk, spans.last().voicedSamples)
        val resumed = events.filterIsInstance<VadSegmentEvent.Start>().last()
        assertEquals(chunk, resumed.voicedTail)
        assertTrue(resumed.samples.contentEquals(pause + onset))
        assertTrue(events.none { it is VadSegmentEvent.Discarded })
    }

    @Test
    fun `an onset after a short pause which still fits stays in its existing span`() {
        val c = ScriptedClassifier()
        repeat(45) { c.speech(it) }
        c.speech(46)
        val vad = VadSegmenter("short", Stream.ME, c, silenceTimeoutMs = 512)
        val total = VadSegmenter.MAX_SEGMENT_SAMPLES - 1
        val events = vad.accept(samples(total)) + vad.finish()
        assertEquals(0L until total.toLong(), events.filterIsInstance<VadSegmentEvent.End>().single().span.sampleRange())
    }

    @Test
    fun `trailing silence crossing the cap ends once without opening a silent segment`() {
        val classifier = ScriptedClassifier()
        repeat(46) { classifier.speech(it) } // 11.776 s, close enough that one silence chunk crosses 12 s
        repeat(3) { classifier.silent(46 + it) }
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier, silenceTimeoutMs = 256)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(49) { events += segmenter.accept(samples(chunk)) }
        events += segmenter.finish()

        assertEquals(1, events.filterIsInstance<VadSegmentEvent.End>().size)
        assertEquals(0, events.filterIsInstance<VadSegmentEvent.Discarded>().size)
        assertEquals(1, events.filterIsInstance<VadSegmentEvent.Start>().size)
    }

    @Test
    fun `capture supplied absolute start samples are preserved in the span`() {
        val classifier = ScriptedClassifier()
        repeat(2) { classifier.silent(it) }
        repeat(5) { classifier.speech(2 + it) }
        repeat(2) { classifier.silent(7 + it) }

        val segmenter = VadSegmenter("s1", Stream.THEM, classifier, silenceTimeoutMs = 256)
        val events = mutableListOf<VadSegmentEvent>()
        var start = 1_000L
        repeat(9) {
            events += segmenter.accept(samples(chunk), startSample = start)
            start += chunk
        }

        val end = events.filterIsInstance<VadSegmentEvent.End>().single()
        assertEquals("s1/them/1000", end.span.id)
        assertEquals(1_000L, end.span.startSample)
        assertEquals(1_000L + 7 * chunk, end.span.endSample)
    }

    @Test
    fun `a sample discontinuity fails loudly rather than compressing the timeline`() {
        val classifier = ScriptedClassifier()
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        segmenter.accept(samples(chunk), startSample = 0)
        val error = runCatching { segmenter.accept(samples(chunk), startSample = 10_000) }.exceptionOrNull()
        assertTrue("expected a discontinuity error, got $error", error is IllegalArgumentException)
    }

    @Test
    fun `the default five second pause keeps a short silence inside one segment`() {
        val classifier = ScriptedClassifier()
        repeat(2) { classifier.silent(it) }
        repeat(5) { classifier.speech(2 + it) }
        repeat(3) { classifier.silent(7 + it) } // 0.768 s, below the five second default
        repeat(5) { classifier.speech(10 + it) }
        repeat(3) { classifier.silent(15 + it) }
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(18) { events += segmenter.accept(samples(chunk)) }
        events += segmenter.finish()
        val end = events.filterIsInstance<VadSegmentEvent.End>().single()
        assertEquals(0L, end.span.startSample)
        assertEquals(15L * chunk, end.span.endSample)
        assertEquals(10 * chunk, end.span.voicedSamples)
    }

    @Test
    fun `zero disables silence closure but not the twelve second cap`() {
        val classifier = ScriptedClassifier()
        repeat(5) { classifier.speech(it) }
        repeat(20) { classifier.silent(5 + it) } // 5.12 s, longer than the default
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier, silenceTimeoutMs = 0)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(25) { events += segmenter.accept(samples(chunk)) }
        assertTrue("no silence boundary with timeout disabled", events.none { it is VadSegmentEvent.End })
        val finished = segmenter.finish().filterIsInstance<VadSegmentEvent.End>().single()
        assertEquals(5L * chunk, finished.span.endSample)
    }

    @Test
    fun `finish flushes a trailing segment at the last real sample`() {
        val classifier = ScriptedClassifier()
        repeat(6) { classifier.speech(it) }
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(6) { events += segmenter.accept(samples(chunk)) }
        events += segmenter.finish()

        val end = events.filterIsInstance<VadSegmentEvent.End>().single()
        assertEquals(0L, end.span.startSample)
        assertEquals(6L * chunk, end.span.endSample)
        assertEquals(6 * chunk, end.span.voicedSamples)
    }

    @Test
    fun `arbitrary input chunk sizes are assembled into exact vad chunks`() {
        val classifier = ScriptedClassifier()
        repeat(2) { classifier.silent(it) }
        repeat(5) { classifier.speech(2 + it) }
        repeat(2) { classifier.silent(7 + it) }

        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        val events = mutableListOf<VadSegmentEvent>()
        // 17_000 samples: four full 4096 chunks plus a partial fifth, then the rest in differently sized calls.
        events += segmenter.accept(samples(17_000))
        events += segmenter.accept(samples(9_000))
        events += segmenter.finish()

        assertTrue(classifier.chunkSizes.isNotEmpty())
        assertTrue(
            "the classifier must only ever see full 4096-sample chunks, got ${classifier.chunkSizes}",
            classifier.chunkSizes.all { it == chunk }
        )
        assertEquals(1, events.filterIsInstance<VadSegmentEvent.End>().size)
    }

    @Test
    fun `the final partial chunk is classified once and ended at its real length`() {
        val classifier = ScriptedClassifier()
        repeat(5) { classifier.speech(it) }
        val segmenter = VadSegmenter("s1", Stream.THEM, classifier)
        val total = 4 * chunk + 1000
        segmenter.accept(samples(total))
        val events = segmenter.finish()

        val end = events.filterIsInstance<VadSegmentEvent.End>().single()
        assertEquals(total.toLong(), end.span.endSample)
        assertEquals(5, classifier.chunkSizes.size) // four full + one padded
    }

    @Test
    fun `a discarded segment resets before the next start`() {
        val classifier = ScriptedClassifier()
        repeat(2) { classifier.silent(it) }
        repeat(2) { classifier.speech(2 + it) } // 0.512 s, discarded
        repeat(2) { classifier.silent(4 + it) }
        repeat(5) { classifier.speech(6 + it) } // 1.28 s, accepted
        repeat(2) { classifier.silent(11 + it) }

        val segmenter = VadSegmenter("s1", Stream.THEM, classifier, silenceTimeoutMs = 256)
        val events = mutableListOf<VadSegmentEvent>()
        repeat(13) { events += segmenter.accept(samples(chunk)) }

        assertEquals(1, events.filterIsInstance<VadSegmentEvent.Discarded>().size)
        val end = events.filterIsInstance<VadSegmentEvent.End>().single()
        // Two starts: the discarded attempt and the accepted one. The accepted start carries the one silent
        // chunk that was available as preroll after the discard (chunk 5).
        assertEquals(2, events.filterIsInstance<VadSegmentEvent.Start>().size)
        assertEquals(4L * chunk, end.span.startSample)
    }
}

/**
 * A classifier driven by absolute chunk index, so each test can describe the audio as a timeline rather than
 * interleave speech flags with buffers.
 */
private class ScriptedClassifier : VadChunkClassifier {
    private val speech = mutableMapOf<Int, Boolean>()
    val chunkSizes = mutableListOf<Int>()
    private var index = 0

    fun speech(at: Int) { speech[at] = true }
    fun silent(at: Int) { speech[at] = false }

    override fun isSpeech(chunk: FloatArray): Boolean {
        chunkSizes += chunk.size
        return speech[index++] ?: false
    }
}
