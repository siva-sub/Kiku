package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FastReplayTest {
    private val input = FloatArray(24576) { .25f }
    private val voices = listOf(input, FloatArray(input.size) { -.25f })
    private var calls = 0
    private var conventional = 0

    @Test
    fun `usable fast results do not open the fallback and never publish the mixture`() = runTest {
        val lines = replay { voices }
        assertEquals(1, calls)
        assertEquals(0, conventional)
        assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
    }

    @Test
    fun `failure duplicate silence and one empty transcript retry the original on SepFormer`() = runTest {
        for (case in 0..4) {
            val lines = replay {
                when (case) {
                    0 -> error("missing fast graph")
                    1 -> listOf(input, input)
                    2 -> listOf(input, FloatArray(input.size))
                    3 -> listOf(input, FloatArray(input.size) { .5f }) // decoder returns blank
                    else -> emptyList()
                }
            }
            assertEquals(case + 1, conventional)
            assertEquals(listOf("a", "b"), lines.map { it.text })
            assertEquals(listOf(0, 1), lines.map { it.sourceIndex })
        }
    }

    @Test
    fun `two failures retain mixed text without attaching a mixed voiceprint`() = runTest {
        val mixed = replay(fallback = emptyList()) { emptyList() }.single()
        assertEquals(1, conventional)
        assertTrue(mixed.unresolvedOverlap)
        assertNull(mixed.voicedAudio)
        assertEquals("a", mixed.text)
    }

    @Test
    fun `cancellation never retries another expensive model`() {
        assertThrows(CancellationException::class.java) {
            runTest { replay { throw CancellationException() } }
        }
        assertEquals(0, conventional)
    }

    private suspend fun replay(
        fallback: List<FloatArray> = voices, fast: () -> List<FloatArray>
    ): List<LiveSegment> {
        val replay = OverlapReplay(
            detect = { SpeechActivity.Simultaneous },
            separate = { check(it.contentEquals(input)); conventional++; fallback },
            voice = { VadChunkClassifier { it[0] != 0f } },
            fastSeparate = { calls++; fast() }
        )
        val slot = SpecialistAsr({ object : SpokenLanguageId {
            override fun scores(samples: FloatArray) = mapOf("en" to 0.0, "zh" to -8.0)
            override fun close() = Unit
        } }) { Decoder() }
        slot.prepare({}, {})
        return try {
            val pass = LivePass("test", Stream.THEM, slot, { true }, overlap = replay)
            pass.begin()
            pass.accept(input) + pass.finish()
        } finally {
            slot.close()
        }
    }

    private class Decoder : StreamingAsrSlot {
        private var spoken = ""
        override val displayName = "test"
        override val capabilities = AsrCapabilities(streaming = true)
        override fun fork() = Decoder()
        override fun startStream() = resetStream()
        override suspend fun accept(samples: FloatArray): String {
            if (samples.isNotEmpty()) spoken = when (samples[0]) { .25f -> "a"; -.25f -> "b"; else -> "" }
            return spoken
        }
        override fun isEndpoint() = false
        override suspend fun finishSegment() = spoken
        override fun resetStream() { spoken = "" }
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) =
            error("use the streaming decoder")
        override fun close() = resetStream()
    }
}
