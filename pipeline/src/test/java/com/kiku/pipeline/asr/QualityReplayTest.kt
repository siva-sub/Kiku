package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityReplayTest {
    private val calls = mutableListOf<String>()
    private val verified = mutableListOf<FloatArray>()
    private val stages = mutableListOf<SpeechStage>()
    private val mix = pcm(24_576, .7f)
    private val voices = tracks(mix.size)

    @Test
    fun `short overlap verifies both quality tracks before releasing anonymous text without biometric PCM`() = runTest {
        val turns = replay()
        assertEquals(listOf("quality"), calls)
        assertEquals(listOf(SpeechStage.CHECKING, SpeechStage.SEPARATING), stages)
        assertEquals(listOf("ENGLISH-a", "ENGLISH-b"), turns.map { it.text })
        assertEquals(listOf(0, 1), turns.map { it.sourceIndex })
        assertEquals(2, verified.size)
        turns.forEachIndexed { i, turn ->
            assertArrayEquals(voices[i], verified[i], 0f)
            assertEquals(960L, turn.span.startSample)
            assertEquals(960L + mix.size, turn.span.endSample)
            assertNull(turn.voicedAudio)
        }
    }

    @Test
    fun `only simultaneous turns from half a second through four seconds request quality`() = runTest {
        replay(activity = SpeechActivity.Single)
        replay(activity = SpeechActivity.Handoff(mix.size / 2))
        assertTrue(calls.isEmpty())
        for (size in listOf(7_999, 8_000, 64_000, 64_001)) {
            calls.clear()
            replay(input = pcm(size, .8f))
            assertEquals(size in 8_000..64_000, "quality" in calls)
        }
    }

    @Test
    fun `a solo timing vote cannot request quality even when too short for an anonymous excerpt`() = runTest {
        replay(timing = { IntArray(799) { 1 } })
        assertTrue("quality" !in calls)
    }

    @Test
    fun `bad or partially decoded quality output retries fast on the untouched mix`() = runTest {
        for (bad in listOf(emptyList(), listOf(mix, mix), listOf(mix, pcm(mix.size, .5f)))) {
            calls.clear()
            val turns = replay(quality = { bad })
            assertEquals(listOf("quality", "fast"), calls)
            assertEquals(listOf("ENGLISH-a", "ENGLISH-b"), turns.map { it.text })
            turns.forEachIndexed { i, turn -> assertArrayEquals(voices[i], turn.voicedAudio, 0f) }
        }
    }

    @Test
    fun `quality load failure and failed fast decode still try SepFormer on the original`() = runTest {
        val turns = replay(quality = { error("missing graph") }, fast = { emptyList() })
        assertEquals(listOf("quality", "fast", "SepFormer"), calls)
        assertEquals(listOf("ENGLISH-a", "ENGLISH-b"), turns.map { it.text })
        assertTrue(SpeechStage.RETRYING in stages)
    }

    @Test
    fun `cancellation while separating does not try another graph`() {
        assertThrows(CancellationException::class.java) {
            runTest { replay(quality = { throw CancellationException() }) }
        }
        assertEquals(listOf("quality"), calls)
    }

    private suspend fun replay(
        input: FloatArray = mix, activity: SpeechActivity = SpeechActivity.Simultaneous,
        timing: ((FloatArray) -> IntArray)? = null,
        quality: () -> List<FloatArray> = { tracks(input.size) }, fast: () -> List<FloatArray> = { tracks(input.size) }
    ): List<LiveSegment> {
        val span = SpeechSpan("id", Stream.THEM, 960L, 960L + input.size, input.size)
        val original = input.copyOf()
        val replay = OverlapReplay(
            detect = { activity },
            separate = { calls += "SepFormer"; assertArrayEquals(original, it, 0f); voices },
            voice = { VadChunkClassifier { true } },
            fastSeparate = { calls += "fast"; assertArrayEquals(original, it, 0f); fast() },
            diarizen = timing,
            qualitySeparate = { calls += "quality"; assertArrayEquals(original, it, 0f); quality() }
        )
        val verifier = SelectiveVerifier({ lid { verified += it; -6.0 } }, { error(it) })
        val finals = RegionalFinals({ "regional" }, { error(it) }, verifier)
        val slot = SpecialistAsr({ lid { -1.0 } }, ::Decoder)
        try {
            slot.prepare({}, {})
            return replay.resolve(LiveSegment(span, "mix", voicedAudio = input), input, slot,
                RoutedFinal(SpeechRoute.ENGLISH, "mix", null), finals, stages::add)
        } finally {
            slot.close()
            verifier.close()
            replay.close()
        }
    }

    private fun pcm(size: Int, gain: Float) = FloatArray(size) { if (it % 2 == 0) gain else -gain }
    private fun tracks(size: Int) = listOf(pcm(size, .25f), pcm(size, -.25f))

    private fun lid(other: (FloatArray) -> Double) = object : SpokenLanguageId {
        override fun scores(samples: FloatArray) = mapOf("en" to 0.0, "zh" to other(samples))
        override fun close() = Unit
    }

    private class Decoder(private val route: SpeechRoute) : StreamingAsrSlot {
        private var spoken = ""
        override val displayName = route.name
        override val capabilities = AsrCapabilities(streaming = true)
        override fun fork() = Decoder(route)
        override fun startStream() = resetStream()
        override suspend fun accept(samples: FloatArray): String {
            spoken = when (samples.first()) {
                .25f -> "$route-a"
                -.25f -> "$route-b"
                .5f -> ""
                else -> "partial"
            }
            return spoken
        }
        override fun isEndpoint() = false
        override suspend fun finishSegment() = spoken
        override fun resetStream() { spoken = "" }
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) =
            error("streaming only")
        override fun close() = resetStream()
    }
}
