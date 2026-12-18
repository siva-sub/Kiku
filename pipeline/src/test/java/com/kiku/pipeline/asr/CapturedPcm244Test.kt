package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturedPcm244Test {
    @Test
    fun `both passes decode all captured PCM in exact windows without touching VAD`() = runBlocking {
        val events = mutableListOf<String>()
        val live = RecordingLive(events)
        val final = RecordingFinal(events)
        val cap = 12_003
        val remote = pcm(2 * cap + 3).apply {
            for (index in cap - 100 until cap + 100) this[index] = signedZero(index)
            for (index in 2 * cap until size) this[index] = signedZero(index)
        }
        val mic = FloatArray(cap, ::signedZero)
        val coordinator = TwoPassTranscription(
            sessionId = "capture",
            live = live,
            final = final,
            vad = RecordingVad(events),
            minSpeechSamples = 4_000,
            maxSegmentSamples = cap,
            silenceTimeoutMs = 1,
            audioRouting = AsrAudioRouting.CAPTURED_PCM
        )

        val result = coordinator.run(listOf(audio(Stream.THEM, remote), audio(Stream.ME, mic)))

        assertCapturedWindows(
            listOf(
                0L until cap.toLong(),
                cap.toLong() until 2L * cap,
                2L * cap until remote.size.toLong(),
                0L until mic.size.toLong()
            ),
            result.spans
        )
        assertEquals(listOf(Stream.THEM, Stream.THEM, Stream.THEM, Stream.ME), result.spans.map { it.stream })
        assertEquals(4, result.spans.map { it.id }.distinct().size)
        assertEquals(result.spans, result.live.map { it.span })
        assertEquals(result.spans, result.final.map { it.span })
        assertTrue(result.live.all { it.text.isEmpty() })
        assertTrue(result.final.all { it.text.isEmpty() })
        val windows = listOf(
            remote.copyOfRange(0, cap),
            remote.copyOfRange(cap, 2 * cap),
            remote.copyOfRange(2 * cap, remote.size),
            mic
        )
        assertPcmWindows(windows, live.decoded)
        assertPcmWindows(windows, final.decoded)
        assertEquals(remote.size + mic.size, live.acceptedSampleCount)
        assertEquals(
            listOf("live.prepare", "live.start", "live.start", "live.close", "final.prepare", "final.close"),
            events
        )
    }

    @Test
    fun `captured audio source ending early fails without preparing the final decoder`() = runBlocking {
        val events = mutableListOf<String>()
        val live = RecordingLive(events)
        val final = RecordingFinal(events)
        val source = object : AudioSource {
            override val sampleCount = 1L
            override fun read(startSample: Long, count: Int): FloatArray = floatArrayOf()
        }
        val coordinator = TwoPassTranscription(
            sessionId = "capture",
            live = live,
            final = final,
            vad = RecordingVad(events),
            audioRouting = AsrAudioRouting.CAPTURED_PCM
        )

        val failure = runCatching { coordinator.run(listOf(StreamAudio(Stream.THEM, source))) }.exceptionOrNull()

        assertTrue("Expected a failure for missing captured PCM, got $failure", failure is IllegalArgumentException)
        assertEquals(0, live.acceptedSampleCount)
        assertEquals(listOf("live.prepare", "live.start", "live.close"), events)
    }

    @Test
    fun `live emits full caps at absolute positions and flushes the short tail only at finish`() = runBlocking {
        val live = RecordingLive()
        val partialIds = mutableListOf<String>()
        val cap = 11
        val base = 3_456_789_013L
        val samples = pcm(2 * cap + 3)
        val pass = capturedPass(live, cap) { _, id, _ -> partialIds += id }
        pass.begin()

        assertTrue(pass.accept(floatArrayOf()).isEmpty())
        assertEquals(0, live.acceptedSampleCount)
        assertTrue(partialIds.isEmpty())
        assertTrue(pass.accept(samples.copyOfRange(0, 4), base).isEmpty())
        assertEquals(4, live.acceptedSampleCount)
        assertEquals(1, partialIds.distinct().size)
        assertTrue(pass.accept(floatArrayOf(), base + 4).isEmpty())
        assertEquals(4, live.acceptedSampleCount)

        val caps = pass.accept(samples.copyOfRange(4, samples.size))
        assertCapturedWindows(listOf(base until base + cap, base + cap until base + 2 * cap), caps.map { it.span })
        assertEquals(listOf(cap, cap), live.decoded.map { it.size })

        val tail = pass.finish()
        assertCapturedWindows(listOf(base + 2 * cap until base + samples.size), tail.map { it.span })
        assertTrue(pass.finish().isEmpty())
        assertEquals((caps + tail).map { it.span.id }, partialIds.distinct())
        assertEquals(samples.size, live.acceptedSampleCount)
        assertPcmWindows(
            listOf(
                samples.copyOfRange(0, cap),
                samples.copyOfRange(cap, 2 * cap),
                samples.copyOfRange(2 * cap, samples.size)
            ),
            live.decoded
        )
    }

    @Test
    fun `gap is rejected before any part of the push can close the active window`() = runBlocking {
        val live = RecordingLive()
        val pass = capturedPass(live, cap = 5)
        val base = 200L
        val prefix = floatArrayOf(-0.0f, 0.0f, -0.25f, 0.75f)
        val suffix = floatArrayOf(-0.5f, -0.0f)
        pass.begin()
        assertTrue(pass.accept(prefix, base).isEmpty())

        assertRejectedPush(pass, floatArrayOf(0.875f, -0.875f), base + 5)
        assertEquals(prefix.size, live.acceptedSampleCount)
        assertTrue(live.decoded.isEmpty())

        assertCapturedWindows(listOf(base until base + 5), pass.accept(suffix, base + 4).map { it.span })
        assertCapturedWindows(listOf(base + 5 until base + 6), pass.finish().map { it.span })
        assertPcmWindows(listOf(prefix + suffix[0], floatArrayOf(suffix[1])), live.decoded)
    }

    @Test
    fun `clock overflow rejects the whole push but allows a window to end at Long MAX_VALUE`() = runBlocking {
        val live = RecordingLive()
        val pass = capturedPass(live, cap = 4)
        val base = Long.MAX_VALUE - 5
        val prefix = floatArrayOf(-0.75f, 0.0f)
        val suffix = floatArrayOf(-0.0f, 0.25f, -0.0f)
        pass.begin()
        assertTrue(pass.accept(prefix, base).isEmpty())

        assertRejectedPush(pass, floatArrayOf(0.875f, -0.875f, 0.25f, -0.25f), base + 2)
        assertEquals(prefix.size, live.acceptedSampleCount)
        assertTrue(live.decoded.isEmpty())

        assertCapturedWindows(listOf(base until base + 4), pass.accept(suffix).map { it.span })
        assertCapturedWindows(listOf(base + 4 until Long.MAX_VALUE), pass.finish().map { it.span })
        assertPcmWindows(listOf(prefix + suffix.copyOfRange(0, 2), floatArrayOf(suffix[2])), live.decoded)
    }

    @Test
    fun `omitting the routing option still gates on VAD and keeps its two stream lifecycle`() = runBlocking {
        val events = mutableListOf<String>()
        val live = RecordingLive(events)
        val final = RecordingFinal(events)
        val chunkSize = VadSegmenter.CHUNK_SAMPLES
        val remote = pcm(chunkSize).apply { this[0] = 0.5f }
        val mic = pcm(chunkSize).apply { this[0] = -0.5f }
        val coordinator = TwoPassTranscription(
            sessionId = "default",
            live = live,
            final = final,
            vad = RecordingVad(events),
            minSpeechSamples = chunkSize
        )

        val result = coordinator.run(listOf(audio(Stream.THEM, remote), audio(Stream.ME, mic)))

        val span = SpeechSpan("default/them/0", Stream.THEM, 0L, chunkSize.toLong(), voicedSamples = chunkSize)
        assertEquals(AsrAudioRouting.VAD_GATED, span.boundaryOrigin)
        assertEquals(listOf(span), result.spans)
        assertPcmWindows(listOf(remote), live.decoded)
        assertPcmWindows(listOf(remote), final.decoded)
        assertEquals(
            listOf("vad.prepare", "live.prepare", "live.start", "vad.classify", "vad.reset", "live.start",
                "vad.classify", "live.close", "vad.close", "final.prepare", "final.close"),
            events
        )
    }

    private fun capturedPass(
        live: RecordingLive,
        cap: Int,
        onPartial: (Stream, String, String) -> Unit = { _, _, _ -> }
    ): LivePass = LivePass(
        sessionId = "capture",
        stream = Stream.THEM,
        slot = live,
        vad = VadChunkClassifier { error("Captured PCM must not be classified") },
        minSpeechSamples = cap - 1,
        maxSegmentSamples = cap,
        onPartial = onPartial,
        audioRouting = AsrAudioRouting.CAPTURED_PCM
    )

    private fun assertCapturedWindows(expected: List<LongRange>, spans: List<SpeechSpan>) {
        assertEquals(expected, spans.map { it.sampleRange() })
        for (span in spans) {
            assertEquals(AsrAudioRouting.CAPTURED_PCM, span.boundaryOrigin)
            assertEquals(0, span.voicedSamples)
        }
    }

    private fun audio(stream: Stream, samples: FloatArray): StreamAudio =
        StreamAudio(stream, FloatArrayAudioSource(samples))

    private fun signedZero(index: Int): Float = if (index % 2 == 0) -0.0f else 0.0f

    private fun pcm(size: Int): FloatArray = FloatArray(size) { index ->
        if (index % 13 < 2) signedZero(index) else ((index % 97) - 48) / 64f
    }

    private fun assertPcmWindows(expected: List<FloatArray>, actual: List<IntArray>) {
        assertEquals(expected.size, actual.size)
        for (index in expected.indices) {
            assertArrayEquals("Raw PCM bits in window $index", expected[index].rawBits(), actual[index])
        }
    }

    private suspend fun assertRejectedPush(pass: LivePass, samples: FloatArray, startSample: Long) {
        val error = runCatching { pass.accept(samples, startSample) }.exceptionOrNull()
        assertTrue("Expected an invalid sample clock at $startSample, got $error", error is IllegalArgumentException)
    }

    private class RecordingVad(private val events: MutableList<String>) : VadSlot {
        override val displayName = "recording VAD"
        override fun status(): SlotStatus = SlotStatus.Ready

        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
            events += "vad.prepare"
        }

        override fun isSpeech(chunk: FloatArray): Boolean {
            events += "vad.classify"
            return chunk.first() > 0f
        }

        override fun reset() {
            events += "vad.reset"
        }

        override fun close() {
            events += "vad.close"
        }
    }

    private class RecordingLive(private val events: MutableList<String> = mutableListOf()) : StreamingAsrSlot {
        override val displayName = "recording live ASR"
        override val capabilities = AsrCapabilities(streaming = true)
        val decoded = mutableListOf<IntArray>()
        var acceptedSampleCount = 0
            private set
        private val pending = mutableListOf<Int>()

        override fun status(): SlotStatus = SlotStatus.Ready

        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
            events += "live.prepare"
        }

        override fun startStream() {
            events += "live.start"
        }

        override suspend fun accept(samples: FloatArray): String {
            check(samples.isNotEmpty()) { "The live decoder must not receive empty PCM" }
            acceptedSampleCount += samples.size
            for (sample in samples) pending += sample.toRawBits()
            return ""
        }

        override fun isEndpoint(): Boolean = error("The live decoder does not determine the boundaries")

        override suspend fun finishSegment(): String {
            decoded += pending.toIntArray()
            pending.clear()
            return ""
        }

        override fun resetStream() {
            events += "live.reset"
            pending.clear()
        }

        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
            error("The live path must not call batch inference")

        override fun close() {
            events += "live.close"
        }
    }

    private class RecordingFinal(private val events: MutableList<String>) : AsrSlot {
        override val displayName = "recording final ASR"
        override val capabilities = AsrCapabilities()
        val decoded = mutableListOf<IntArray>()

        override fun status(): SlotStatus = SlotStatus.Ready

        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
            events += "final.prepare"
        }

        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String {
            decoded += samples.rawBits()
            return ""
        }

        override fun close() {
            events += "final.close"
        }
    }
}

private fun FloatArray.rawBits(): IntArray = IntArray(size) { this[it].toRawBits() }
