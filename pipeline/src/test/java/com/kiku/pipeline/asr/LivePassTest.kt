package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePassTest {
    @Test fun `separation off keeps the routed pass but never opens a separator`() = runTest {
        val slot = specialist()
        val pass = LivePass("solo", Stream.ME, slot, { true }, minSpeechSamples = 8_000,
            overlap = OverlapReplay.withoutSeparation(), worker = BufferedSpeechWorker(this))
        pass.begin()
        pass.accept(FloatArray(8_000) { ((it % 131) - 65) / 128f })
        val line = pass.finish().single()
        assertTrue(line.text.isNotBlank())
        assertEquals("Regional", line.decoderName)
        assertEquals(null, line.voicedAudio)
        assertTrue(line.voiceMatchingBlocked)
        assertEquals(false, line.unresolvedOverlap)
        slot.close()
    }

    @Test
    fun `a blank routed result does not credit the selected decoder`() = runTest {
        val slot = specialist(result = "  ")
        val pass = LivePass("blank", Stream.ME, slot, { true })
        pass.begin()
        pass.accept(FloatArray(24_576) { ((it % 67) - 33) / 64f })
        val line = pass.finish().single()
        assertTrue(line.text.isBlank())
        assertEquals(null, line.decoderName)
        slot.close()
    }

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
    fun `blank decoder lookahead cannot clear a readable draft before the turn ends`() = runTest {
        for (policy in AsrAudioRouting.entries) {
            val drafts = mutableListOf<String>()
            val slot = object : RecordingStream() {
                val partials = ArrayDeque(listOf("Have we", "  ", "", "Have we agreed"))
                override suspend fun accept(samples: FloatArray): String {
                    super.accept(samples)
                    return partials.removeFirst()
                }
            }
            val pass = LivePass("m", Stream.THEM, slot, { true }, { _, _, text -> drafts += text },
                audioRouting = policy)
            pass.begin()
            repeat(4) { pass.accept(FloatArray(VadSegmenter.CHUNK_SAMPLES) { 0.3f }) }
            assertEquals(policy.name, listOf("Have we", "Have we agreed"), drafts)
            assertEquals("span 1", pass.finish().single().text)
        }
    }

    @Test
    fun `both streams seal their tails before waiting for earlier overlap work at stop`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val stages = mutableListOf<SpeechProgress>()
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler), onProgress = stages::add)
        repeat(3) { worker.submit { gate.await(); emptyList() } }
        val replay = OverlapReplay({ SpeechActivity.Single }, { error("not mixed") }, { error("no tracks") })
        val root = specialist()
        val mic = root.fork()
        val passes = listOf(Stream.THEM to root, Stream.ME to mic).map { (stream, slot) ->
            LivePass("stop", stream, slot, { true }, minSpeechSamples = 8_000, overlap = replay, worker = worker)
        }
        val tail = FloatArray(8_000) { ((it % 131) - 65) / 128f }
        for (pass in passes) {
            pass.begin()
            pass.accept(tail, 400L)
        }
        val stopping = async { passes.flatMap { it.finish() } }
        testScheduler.runCurrent()
        val sealed = stages.map { it.id }
        gate.complete(Unit)
        val turns = stopping.await()
        assertEquals(listOf("stop/them/400", "stop/me/400"), sealed)
        assertEquals(listOf(Stream.THEM, Stream.ME), stages.map { it.stream })
        assertEquals(sealed, turns.map { it.span.id })
        assertTrue(turns.none { it.voiceMatchingBlocked })
        turns.forEach { assertArrayEquals(tail, it.voicedAudio, 0f) }
        assertTrue(worker.poll().isEmpty())
        mic.close()
        root.close()
    }

    @Test
    fun `tape backlog and stop skip speculative decodes but preserve votes and real PCM`() = runTest {
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler))
        val decoders = mutableListOf<SpeechRoute>()
        val slot = specialist(decoders)
        slot.preload(setOf(SpeechRoute.REGIONAL, SpeechRoute.ENGLISH)) { error(it) }
        val drafts = mutableListOf<String>()
        val pass = LivePass("behind", Stream.ME, slot, { true }, { _, _, text -> drafts += text },
            maxSegmentSamples = 24_576, worker = worker)
        pass.begin()
        val audio = FloatArray(24_576) { ((it % 67) - 33) / 64f }
        worker.setReadAhead(audio.size.toLong(), terminal = false)
        val delayed = pass.accept(audio)
        worker.setReadAhead(0, terminal = false)
        val current = pass.accept(audio)
        worker.setReadAhead(0, terminal = true)
        val ending = pass.accept(audio) + pass.finish()
        val english = SpeechRoute.ENGLISH
        assertEquals(listOf(english, SpeechRoute.REGIONAL, english, english), decoders)
        assertTrue("Still preview live audio", SpeechRoute.REGIONAL.name in drafts)
        val turns = delayed + current + ending
        assertEquals(listOf(0L, 24_576L, 49_152L), turns.map { it.span.startSample })
        assertEquals(List(3) { "VoxNexus English" }, turns.map { it.decoderName })
        turns.forEach { assertArrayEquals(audio, it.voicedAudio, 0f) }
        slot.close()
    }

    private suspend fun specialist(
        decoders: MutableList<SpeechRoute> = mutableListOf(), result: String? = null
    ) = SpecialistAsr({
        object : SpokenLanguageId {
            override fun scores(samples: FloatArray) = mapOf("en" to 0.0, "zh" to -8.0)
            override fun close() = Unit
        }
    }) { route ->
        object : RecordingStream() {
            override fun fork() = RecordingStream(route.name, result).also { decoders += route }
        }
    }.also { it.prepare({}, {}) }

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

    private open class RecordingStream(
        private val draft: String = "", private val result: String? = null
    ) : StreamingAsrSlot {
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
            return result ?: "span ${finished.size}"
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
