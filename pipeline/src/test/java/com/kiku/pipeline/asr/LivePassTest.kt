package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePassTest {
    @Test
    fun `the live decoder gets each real sample of a short continuation exactly once`() = runTest {
        val cap = VadSegmenter.MAX_SEGMENT_SAMPLES
        val total = cap + 5_319
        val baseline = FloatArray(total) { ((it % 839) - 419) / 420f }
        val slot = RecordingStream()
        val pass = LivePass("absolute", Stream.THEM, slot, VadChunkClassifier { true })
        val base = 4_017L
        pass.begin()
        val completed = mutableListOf<LiveSegment>()
        var offset = 0
        while (offset < total) {
            val length = minOf(total - offset, (offset % 5_033) + 83)
            completed += pass.accept(baseline.copyOfRange(offset, offset + length), base + offset)
            offset += length
        }
        completed += pass.finish()
        assertEquals(listOf("span 1", "span 2"), completed.map { it.text })
        assertEquals(listOf(base until base + cap, base + cap until base + total), completed.map { it.span.sampleRange() })
        assertEquals(listOf(cap, total - cap), slot.finished.map { it.size })
        assertArrayEquals(baseline, slot.finished[0] + slot.finished[1], 0f)
        assertEquals(0, slot.resets)
    }

    @Test
    fun `discarding short speech clears the draft for only that stream and span`() = runTest {
        val slot = RecordingStream("part")
        val drafts = mutableListOf<Triple<Stream, String, String>>()
        val pass = LivePass("m", Stream.ME, slot, { true }, { stream, id, text -> drafts += Triple(stream, id, text) })
        pass.begin()
        pass.accept(FloatArray(VadSegmenter.CHUNK_SAMPLES) { 0.3f }, 800L)
        assertEquals(emptyList<LiveSegment>(), pass.finish())
        assertEquals(1, slot.resets)
        assertEquals(listOf(Triple(Stream.ME, "m/me/800", "part"), Triple(Stream.ME, "m/me/800", "")), drafts)
    }

    @Test
    fun `a provider returning no turns clears the draft instead of leaving an orphan`() = runTest {
        val slot = object : RecordingStream("maybe"), ProviderStreamingAsr {
            override suspend fun finishTurns(span: SpeechSpan) = emptyList<LiveSegment>()
        }
        val drafts = mutableListOf<Triple<Stream, String, String>>()
        val pass = LivePass("m", Stream.THEM, slot, { true },
            { stream, id, text -> drafts += Triple(stream, id, text) }, minSpeechSamples = 1)
        pass.begin()
        pass.accept(FloatArray(VadSegmenter.CHUNK_SAMPLES) { -0.25f })
        assertEquals(emptyList<LiveSegment>(), pass.finish())
        assertEquals(listOf(Triple(Stream.THEM, "m/them/0", "maybe"), Triple(Stream.THEM, "m/them/0", "")), drafts)
    }

    private open class RecordingStream(private val draft: String = "") : StreamingAsrSlot {
        override val displayName = "test recording stream"
        override val capabilities = AsrCapabilities(streaming = true)
        val finished = mutableListOf<FloatArray>()
        var resets = 0
        private val received = ArrayList<Float>()
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override fun startStream() = Unit
        override fun isEndpoint() = false
        override suspend fun accept(samples: FloatArray): String {
            for (sample in samples) received.add(sample)
            return draft
        }
        override suspend fun finishSegment(): String {
            finished += received.toFloatArray()
            received.clear()
            return "span ${finished.size}"
        }
        override fun resetStream() {
            resets++
            received.clear()
        }
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
            error("The live path must not call batch inference")
        override fun close() = Unit
    }
}
