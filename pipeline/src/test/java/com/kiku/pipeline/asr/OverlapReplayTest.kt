package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlapReplayTest {
    private val chunk = VadSegmenter.CHUNK_SAMPLES
    private val graphs = mutableListOf<String>()
    private val opened = mutableListOf<SpeechRoute>()
    private val blocks = mutableListOf<Int>()
    private val progress = mutableListOf<SpeechStage>()
    private val votes = ArrayDeque<String>()

    @Test
    fun `a one-block interruption on either separated track keeps both turns without a slow retry`() = runTest {
        val length = 6 * chunk
        val reply = pcm(chunk, -.2f).copyOf(length)
        val main = pcm(length, .4f)
        for (pair in listOf(listOf(main, reply), listOf(reply, main))) {
            graphs.clear()
            val lines = resolve(length, fast = { pair })
            assertEquals(listOf("fast"), graphs)
            assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
            val short = lines.single { it.text == "reply" }
            assertEquals(8000L, short.span.startSample)
            assertEquals(8000L + chunk, short.span.endSample)
            assertArrayEquals(reply.copyOf(chunk), short.voicedAudio, 0f)
        }
    }

    @Test
    fun `a confirmed interruption gets a short pair attempt even when a long solo excerpt exists`() = runTest {
        val length = 48_000
        val lines = resolve(length, timing = { IntArray(799) { if (it in 57..80) 5 else 1 } })
        assertEquals(listOf("fast"), graphs)
        assertEquals(listOf("main", "reply"), lines.map { it.text })
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
    }

    @Test
    fun `failed short interruption keeps the anonymous primary instead of escalating to the slow graph`() = runTest {
        val lines = resolve(48_000, fast = { emptyList() },
            timing = { IntArray(799) { if (it in 57..80) 5 else 1 } })
        assertEquals(listOf("fast"), graphs)
        val primary = lines.single()
        assertEquals("original", primary.text)
        assertTrue(primary.anonymousPrimary && checkNotNull(primary.voicedAudio).size in 24_000 until 48_000)
    }

    @Test
    fun `a long continuous collision uses one full separator without a spurious short retry`() = runTest {
        val length = VadSegmenter.MAX_SEGMENT_SAMPLES
        val lines = resolve(length)
        assertEquals(listOf("full"), graphs)
        assertEquals(listOf(SpeechStage.CHECKING, SpeechStage.SEPARATING), progress)
        assertEquals(listOf("main", "reply"), lines.map { it.text })
        assertTrue(lines.all { it.span.startSample == 8000L && it.span.sampleCount == length })
    }

    @Test
    fun `a full length replay yields the shared decoder between speech blocks without skipping PCM`() = runTest {
        val length = VadSegmenter.MAX_SEGMENT_SAMPLES
        resolve(length)
        assertEquals(2 * length, blocks.sum())
        assertTrue(blocks.all { it in 1..chunk })
    }

    @Test
    fun `cancellation during a non-suspending separator prevents a subsequent expensive retry`() = runTest {
        val cancelled = launch {
            resolve(24_576, fast = { cancel(); emptyList() })
        }
        cancelled.join()
        assertTrue(cancelled.isCancelled)
        assertEquals(listOf("fast"), graphs)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `a switch on a buffered track opens only its final route and keeps every sample`() = runTest {
        votes.addAll(listOf("en", "zh", "zh", "ms", "ms", "ms"))
        val lines = resolve(56_000)
        assertEquals(listOf(SpeechRoute.REGIONAL), opened)
        assertEquals(listOf("main", "reply"), lines.map { it.text })
        assertArrayEquals(pcm(56_000, .4f), lines.first().voicedAudio, 0f)
    }

    @Test fun `enrolled voices with separation off may vote only for a screened solo turn`() = runTest {
        for (activity in listOf(SpeechActivity.Single, SpeechActivity.Handoff(chunk), SpeechActivity.Simultaneous)) {
            val guard = OverlapReplay.screenOnly({ activity }, {}, {})
            val turn = resolve(32_000, screen = guard).single()
            assertEquals("original", turn.text)
            assertEquals(activity == SpeechActivity.Single, turn.voicedAudio != null)
            assertEquals(activity != SpeechActivity.Single, turn.voiceMatchingBlocked)
            assertTrue(graphs.isEmpty())
        }
    }

    private suspend fun resolve(
        length: Int, fast: (FloatArray) -> List<FloatArray> = { tracks(it.size) },
        timing: ((FloatArray) -> IntArray)? = null, screen: OverlapReplay? = null
    ): List<LiveSegment> {
        val replay = screen ?: OverlapReplay(
            detect = { SpeechActivity.Simultaneous },
            separate = { graphs += "full"; tracks(it.size) },
            voice = { VadChunkClassifier { it.first() != 0f } },
            fastSeparate = { graphs += "fast"; fast(it) },
            diarizen = timing
        )
        val slot = SpecialistAsr({ object : SpokenLanguageId {
            override fun scores(samples: FloatArray): Map<String, Double> =
                mapOf((votes.removeFirstOrNull() ?: "ms") to 0.0, "ta" to -8.0)
            override fun close() = Unit
        } }) { opened += it; Decoder() }
        val span = SpeechSpan("meeting", Stream.ME, 8000L, 8000L + length, length)
        val live = LiveSegment(span, "original", voicedAudio = pcm(length, .3f).takeIf { screen != null })
        val final = RoutedFinal(SpeechRoute.REGIONAL, live.text, null)
        slot.prepare({}, {})
        return try {
            replay.resolve(live, pcm(length, .3f), slot, final, progress = progress::add)
        } finally {
            slot.close()
            replay.close()
        }
    }

    private fun tracks(length: Int) = listOf(pcm(length, .4f), pcm(length, -.2f))
    private fun pcm(size: Int, scale: Float) = FloatArray(size) { scale * ((it % 73 + 1) / 74f) }

    private inner class Decoder : StreamingAsrSlot {
        private var words = ""
        override val displayName = "local"
        override val capabilities = AsrCapabilities(streaming = true)
        override fun fork() = Decoder()
        override fun startStream() = resetStream()
        override suspend fun accept(samples: FloatArray): String {
            blocks += samples.size
            if (words.isEmpty()) words = if (samples.first() < 0f) "reply" else "main"
            return words
        }
        override fun isEndpoint() = false
        override suspend fun finishSegment() = words
        override fun resetStream() { words = "" }
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) =
            error("streaming only")
        override fun close() = resetStream()
    }
}
