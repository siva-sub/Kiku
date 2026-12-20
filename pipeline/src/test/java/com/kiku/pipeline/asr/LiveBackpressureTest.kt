package com.kiku.pipeline.asr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveBackpressureTest {
    @Test fun `a slow regional final does not block the fifth draft`() = runTest {
        checkReader(separate = false)
    }

    @Test fun `a slow separated track does not block the fifth draft`() = runTest {
        checkReader(separate = true)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun TestScope.checkReader(separate: Boolean) {
        val gate = CompletableDeferred<Unit>()
        val worker = BufferedSpeechWorker(this, StandardTestDispatcher(testScheduler), liveCapture = true)
        val slot = SpecialistAsr({ object : SpokenLanguageId {
            override fun scores(samples: FloatArray) = mapOf("ms" to 5.0, "en" to 0.0)
            override fun close() = Unit
        } }) { Decoder(gate) }
        slot.prepare({}, {})
        slot.preload(setOf(SpeechRoute.REGIONAL)) { error(it) }
        var checks = 0
        val replay = OverlapReplay(
            detect = {
                checks++
                if (separate) SpeechActivity.Simultaneous else SpeechActivity.Single
            },
            separate = { mix -> listOf(FloatArray(mix.size) { .9f + mix[it] * .05f }, mix) },
            voice = { VadChunkClassifier { true } }
        )
        val finals = RegionalFinals({ gate.await(); "refined" }, { error(it) })
        val drafts = mutableSetOf<String>()
        val pass = LivePass("meeting", Stream.ME, slot, { it[0] > .1f },
            { _, id, text -> if (text.isNotBlank()) drafts.add(id) }, minSpeechSamples = 8_000,
            silenceTimeoutMs = 512, overlap = replay, worker = worker, regionalFinals = finals)
        val committed = mutableListOf<LiveSegment>()
        val block = VadSegmenter.CHUNK_SAMPLES
        val reader = async {
            pass.begin()
            // 37 voiced + two quiet blocks per turn. Four turns fill the queue at 39.936 s.
            repeat(39 * 6) { index ->
                delay(256)
                val x = if (index % 39 < 37) .2f else .002f
                val wave = FloatArray(block) { x * (1f + (it % 13) * .01f) }
                committed += pass.accept(wave, index * block.toLong())
            }
            committed += pass.finish()
        }
        testScheduler.advanceTimeBy(60_000)
        val spoken = drafts.size
        val beforeStop = committed.toList()
        val waitingForNative = !reader.isCompleted
        gate.complete(Unit)
        reader.await()
        slot.close()
        assertEquals(6, spoken)
        assertEquals(6, beforeStop.size)
        assertEquals(drafts.toList(), beforeStop.map { it.span.id })
        assertTrue(beforeStop.all { it.text == "first" && it.decoderName == "Regional" })
        assertTrue(beforeStop.all { it.voiceMatchingBlocked && it.voicedAudio == null })
        assertTrue(waitingForNative)
        assertEquals(beforeStop, committed)
        assertEquals(1, checks)
    }

    private class Decoder(private val gate: CompletableDeferred<Unit>) : StreamingAsrSlot {
        override val displayName = "Test decoder"
        override val capabilities = AsrCapabilities(streaming = true)
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override fun startStream() = Unit
        override fun isEndpoint() = false
        private var separated = false
        override suspend fun accept(samples: FloatArray): String {
            separated = separated || samples.any { it > .8f }
            return "draft"
        }
        override suspend fun finishSegment(): String {
            if (separated) gate.await()
            return "first"
        }
        override fun resetStream() = Unit
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions): String =
            error("not used")
        override fun close() = Unit
        override fun fork() = Decoder(gate)
    }
}
