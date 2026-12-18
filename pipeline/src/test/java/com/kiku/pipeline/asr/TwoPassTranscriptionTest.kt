package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.diarize.SpeakerSpan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR-0004's choreography: the live model is closed before the final model is prepared, both passes see the
 * same VAD spans, and the final text carries the same stable utterance ids.
 */
private class Timeline { val events = mutableListOf<String>() }

class TwoPassTranscriptionTest {

    private val chunk = VadSegmenter.CHUNK_SAMPLES
    private val speechChunks = setOf(2, 3, 4, 5, 6, 10, 11, 12, 13, 14)

    private fun audio(): FloatArray = FloatArray(18 * chunk) { 0.1f }

    @Test
    fun `live closes before final prepares`() = runTest {
        val timeline = Timeline()
        val live = FakeLive(timeline)
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = live, final = final, timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertEquals(2, result.spans.size)
        val liveClose = timeline.events.indexOf("live.close")
        val finalPrepare = timeline.events.indexOf("final.prepare")
        assertTrue("live.close must be called", liveClose >= 0)
        assertTrue("final.prepare must be called", finalPrepare >= 0)
        assertTrue("live.close ($liveClose) must precede final.prepare ($finalPrepare)", liveClose < finalPrepare)
    }

    @Test
    fun `vad and live close before the final model opens`() = runTest {
        val timeline = Timeline()
        val vad = FakeVad(speechChunks, timeline)
        val live = FakeLive(timeline)
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = live, final = final, vad = vad, timeline = timeline)

        coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertTrue(timeline.events.indexOf("vad.close") < timeline.events.indexOf("final.prepare"))
        assertTrue(timeline.events.indexOf("live.close") < timeline.events.indexOf("final.prepare"))
    }

    @Test
    fun `final re-decodes the exact live spans with the same ids`() = runTest {
        val timeline = Timeline()
        val live = FakeLive(timeline)
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = live, final = final, timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertEquals(listOf("s1/them/0", "s1/them/32768"), result.spans.map { it.id })
        assertEquals(result.spans, result.live.map { it.span })
        assertEquals(result.spans, result.final.map { it.span })
        assertEquals(listOf(28_672, 28_672), final.sampleSizes)
        assertEquals(listOf(28_672, 28_672), result.spans.map { it.sampleCount })
    }

    @Test
    fun `the final pass receives five words of context from the previous segment`() = runTest {
        val timeline = Timeline()
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = FakeLive(timeline), final = final, timeline = timeline)

        coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertNull("the first segment has no prior context", final.contexts[0])
        assertEquals("two three four five six", final.contexts[1])
    }

    @Test
    fun `context is tracked per stream and resets for the second stream`() = runTest {
        val timeline = Timeline()
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = FakeLive(timeline), final = final, timeline = timeline)
        val me = FloatArray(18 * chunk) { 0.1f }

        coordinator.run(
            listOf(
                StreamAudio(Stream.THEM, FloatArrayAudioSource(audio())),
                StreamAudio(Stream.ME, FloatArrayAudioSource(me))
            )
        )

        assertEquals(4, final.contexts.size)
        assertNull(final.contexts[0])
        assertEquals("two three four five six", final.contexts[1])
        assertNull("the mic stream starts a fresh context", final.contexts[2])
        assertEquals("two three four five six", final.contexts[3])
    }

    @Test
    fun `optional diarization runs on the remote stream before final prepare`() = runTest {
        val timeline = Timeline()
        val live = FakeLive(timeline)
        val final = FakeFinal(timeline)
        val diarizer = FakeDiarizer(timeline)
        val coordinator = coordinator(live = live, final = final, diarizer = diarizer, timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertEquals(1, diarizer.prepares)
        assertEquals(1, diarizer.labels)
        assertTrue(
            "diarizer must close before final prepare",
            timeline.events.indexOf("diarizer.close") < timeline.events.indexOf("final.prepare")
        )
        assertEquals(
            listOf(SpeakerLabel.Them, SpeakerLabel.Remote(2)),
            result.final.map { it.speaker }
        )
        assertEquals(listOf(0L until 28_672L, 32768L until 61_440L), diarizer.requestedSegments)
    }

    @Test
    fun `mic segments never go to the diarizer and stay You`() = runTest {
        val timeline = Timeline()
        val live = FakeLive(timeline)
        val final = FakeFinal(timeline)
        val diarizer = FakeDiarizer(timeline)
        val coordinator = coordinator(live = live, final = final, diarizer = diarizer, timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.ME, FloatArrayAudioSource(audio()))))

        assertEquals(0, diarizer.prepares)
        assertEquals(0, diarizer.labels)
        assertEquals(listOf(SpeakerLabel.You, SpeakerLabel.You), result.final.map { it.speaker })
    }

    @Test
    fun `without a diarizer the remote stream falls back to Them`() = runTest {
        val timeline = Timeline()
        val coordinator = coordinator(
            live = FakeLive(timeline),
            final = FakeFinal(timeline),
            diarizer = null,
            timeline = timeline
        )

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertEquals(listOf(SpeakerLabel.Them, SpeakerLabel.Them), result.final.map { it.speaker })
        assertEquals(emptyList<SpeakerSpan>(), result.diarization)
    }

    @Test
    fun `live partials carry the stable span id`() = runTest {
        val partials = mutableListOf<Pair<String, String>>()
        val timeline = Timeline()
        val coordinator = coordinator(
            live = FakeLive(timeline),
            final = FakeFinal(timeline),
            onPartial = { _, id, text -> partials += id to text },
            timeline = timeline
        )

        coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertTrue(partials.any { it.first == "s1/them/0" })
        assertTrue(partials.any { it.first == "s1/them/32768" })
    }

    @Test
    fun `a discarded segment is never final decoded`() = runTest {
        // Two silent chunks, two speech chunks (0.512 s, below the one-second minimum), then silence.
        val timeline = Timeline()
        val vad = FakeVad(setOf(2, 3), timeline)
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = FakeLive(timeline), final = final, vad = vad, timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))

        assertEquals(emptyList<SpeechSpan>(), result.spans)
        assertEquals(emptyList<Int>(), final.sampleSizes)
    }

    @Test
    fun `empty audio still closes every prepared model`() = runTest {
        val timeline = Timeline()
        val vad = FakeVad(emptySet(), timeline)
        val live = FakeLive(timeline)
        val final = FakeFinal(timeline)
        val coordinator = coordinator(live = live, final = final, vad = vad, timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(FloatArray(0)))))

        assertEquals(emptyList<SpeechSpan>(), result.spans)
        assertTrue(timeline.events.contains("live.close"))
        assertTrue(timeline.events.contains("final.close"))
        assertTrue(timeline.events.contains("vad.close"))
    }

    @Test
    fun `two streams use independent forked live slots`() = runTest {
        val timeline = Timeline()
        val root = FakeLive(timeline)
        val them = FakeLive(timeline, "live-them")
        val me = FakeLive(timeline, "live-me")
        val factory = LiveSlotFactory { stream -> if (stream == Stream.THEM) them else me }
        val coordinator = coordinator(
            live = root,
            final = FakeFinal(timeline),
            timeline = timeline,
            liveSlots = factory
        )

        val result = coordinator.run(
            listOf(
                StreamAudio(Stream.THEM, FloatArrayAudioSource(audio())),
                StreamAudio(Stream.ME, FloatArrayAudioSource(audio()))
            )
        )

        assertTrue(timeline.events.contains("live-them.start"))
        assertTrue(timeline.events.contains("live-me.start"))
        assertTrue(timeline.events.contains("live-them.close"))
        assertTrue(timeline.events.contains("live-me.close"))
        assertTrue(timeline.events.contains("live.prepare"))
        assertTrue(timeline.events.contains("live.close"))
        assertTrue(
            "forks must close before the shared root",
            timeline.events.indexOf("live-them.close") < timeline.events.indexOf("live.close")
        )
        assertTrue(
            "forks must close before the shared root",
            timeline.events.indexOf("live-me.close") < timeline.events.indexOf("live.close")
        )
        assertEquals(listOf(Stream.THEM, Stream.THEM, Stream.ME, Stream.ME), result.spans.map { it.stream })
    }

    @Test
    fun `a transcript segment converts to an utterance with the same id and span`() = runTest {
        val timeline = Timeline()
        val coordinator = coordinator(live = FakeLive(timeline), final = FakeFinal(timeline), timeline = timeline)

        val result = coordinator.run(listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(audio()))))
        val utterance = result.final.first().toUtterance("s1")

        assertEquals("s1/them/0", utterance.id)
        assertEquals("s1", utterance.sessionId)
        assertEquals(Stream.THEM, utterance.stream)
        assertEquals(0L, utterance.startMs)
        assertEquals(1_792L, utterance.endMs)
    }

    private fun coordinator(
        live: FakeLive,
        final: FakeFinal,
        timeline: Timeline,
        vad: FakeVad = FakeVad(speechChunks, timeline),
        diarizer: DiarizationSlot? = null,
        liveSlots: LiveSlotFactory = LiveSlotFactory { live },
        onPartial: (Stream, String, String) -> Unit = { _, _, _ -> }
    ) = TwoPassTranscription(
        sessionId = "s1",
        live = live,
        final = final,
        vad = vad,
        diarizer = diarizer,
        liveSlots = liveSlots,
        silenceTimeoutMs = 256,
        onPartial = onPartial
    )
}

private class FakeVad(
    private val speech: Set<Int>,
    private val timeline: Timeline
) : VadSlot {
    private var index = 0

    override val displayName = "fake-vad"
    override fun status(): SlotStatus = SlotStatus.Ready
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        timeline.events += "vad.prepare"
    }

    override fun isSpeech(chunk: FloatArray): Boolean = speech.contains(index++)

    override fun reset() {
        timeline.events += "vad.reset"
        index = 0
    }

    override fun close() {
        timeline.events += "vad.close"
    }
}

private class FakeLive(private val timeline: Timeline, private val label: String = "live") : StreamingAsrSlot {
    private var accepts = 0
    private var segments = 0
    private var prepared = false
    private var open = false

    override val displayName = "fake-live"
    override val capabilities = AsrCapabilities(streaming = true)
    override fun status(): SlotStatus = if (prepared) SlotStatus.Ready else SlotStatus.Error("not prepared", "X")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        timeline.events += "$label.prepare"
        prepared = true
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
        "live-batch"

    override fun close() {
        timeline.events += "$label.close"
        prepared = false
        open = false
    }

    override fun startStream() {
        timeline.events += "$label.start"
        open = true
    }

    override suspend fun accept(samples: FloatArray): String {
        check(open) { "accept without an open stream" }
        accepts++
        return "partial-$accepts"
    }

    override fun isEndpoint(): Boolean = false

    override suspend fun finishSegment(): String {
        check(open) { "finishSegment without an open stream" }
        segments++
        return "live-$segments"
    }

    override fun resetStream() {
        timeline.events += "$label.reset"
        open = false
    }
}

private class FakeFinal(private val timeline: Timeline) : AsrSlot {
    val contexts = mutableListOf<String?>()
    val sampleSizes = mutableListOf<Int>()
    private var prepared = false

    override val displayName = "fake-final"
    override val capabilities = AsrCapabilities()
    override fun status(): SlotStatus = if (prepared) SlotStatus.Ready else SlotStatus.Error("not prepared", "X")
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        timeline.events += "final.prepare"
        prepared = true
    }

    override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
        sampleSizes += samples.size
        contexts += previousContext
        return "one two three four five six"
    }

    override fun close() {
        timeline.events += "final.close"
        prepared = false
    }
}

private class FakeDiarizer(private val timeline: Timeline) : DiarizationSlot {
    var prepares = 0
    var labels = 0
    val requestedSegments = mutableListOf<LongRange>()

    override val displayName = "fake-diarizer"
    override fun status(): SlotStatus = SlotStatus.Ready
    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        prepares++
        timeline.events += "diarizer.prepare"
    }

    override suspend fun labelSession(samples: FloatArray, segments: List<LongRange>): List<SpeakerSpan> {
        labels++
        requestedSegments += segments
        return listOf(
            SpeakerSpan(0, 2_048, SpeakerLabel.Them),
            SpeakerSpan(2_048, 4_096, SpeakerLabel.Remote(2))
        )
    }

    override fun close() {
        timeline.events += "diarizer.close"
    }
}
