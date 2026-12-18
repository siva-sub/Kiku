package com.kiku.ml.xasr

import com.kiku.core.SlotStatus
import com.kiku.core.Stream
import com.kiku.pipeline.asr.AsrAudioRouting
import com.kiku.pipeline.asr.LivePass
import com.kiku.pipeline.asr.StreamingAsrSlot
import com.kiku.pipeline.asr.VadChunkClassifier
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Live397Test {
    private val root = File(requireNotNull(System.getenv("KIKU_EARLY397"))).parentFile
    private val table = root.resolve("revision363/pieces-private.bin")
    private val prior = root.resolve("prior284/prior.bin")
    private val graph = root.resolve("mobile374/joint.onnx")

    private fun wave(offset: Int): FloatArray {
        val bytes = root.resolve("return396/train-%03d-private.bin".format(offset)).inputStream().use { it.readNBytes(240000) }
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get() / 32768f }
    }

    @Test fun livePassKeepsLineBetweenEditsAndOneForkCanCloseBeforeTheOther() = runBlocking {
        val first = Live397(graph, table, prior, Mode397.ALL)
        val second = first.fork()
        val waves = listOf(wave(0), wave(1))
        val raw = Early397.open(graph, table.readBytes(), prior.readBytes()).use { engine ->
            waves.map { x -> engine.start(Mode397.ALL).use { it.push(x) + it.finish() } }
        }
        check(raw.all { v -> v.any { !it.value.final && it.value.text.isNotEmpty() } })
        val current = mutableMapOf<Stream, String>()
        suspend fun live(slot: StreamingAsrSlot, stream: Stream): LivePass {
            slot.prepare({}, { check(it == 1.0) })
            check(slot.status() == SlotStatus.Ready && !slot.isEndpoint())
            val pass = LivePass("two", stream, slot, VadChunkClassifier { error("Unexpected VAD") },
                onPartial = { side, _, text -> check(side == stream); current[side] = text },
                audioRouting = AsrAudioRouting.CAPTURED_PCM)
            pass.begin()
            return pass
        }
        val streams = listOf(Stream.ME, Stream.THEM)
        val passes = listOf(live(first, streams[0]), live(second, streams[1]))
        try {
            for (at in 0 until waves.maxOf { it.size } step 320) {
                waves.forEachIndexed { i, x ->
                    if (at < x.size) {
                        val end = minOf(x.size, at + 320)
                        check(passes[i].accept(x.copyOfRange(at, end), at.toLong()).isEmpty())
                        val expected = raw[i].lastOrNull { !it.value.final && it.samples <= end }?.value?.text.orEmpty()
                        check(current[streams[i]] == expected) { "Partial mismatch" }
                    }
                }
            }
            for (i in passes.indices) {
                val result = passes[i].finish().single()
                check(result.text == raw[i].last().value.text && result.span.stream == streams[i])
                check(passes[i].finish().isEmpty())
                if (i == 0) first.close()
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test fun discardAndTrueEndpointsForgetDraftAndAllowPreparationAgain() = runBlocking {
        val slot = Live397(graph, table, prior)
        val x = wave(0)
        repeat(2) {
            slot.prepare({}, {})
            slot.startStream()
            val before = slot.accept(x)
            assertFalse(before.isEmpty())
            check(before == slot.accept(floatArrayOf(0f)))
            slot.resetStream()
            assertEquals("", slot.accept(floatArrayOf()))
            assertEquals("", slot.finishSegment())
            slot.accept(x)
            val expected = slot.finishSegment()
            assertTrue(expected.isNotEmpty())
            check(expected == slot.transcribe(x, null))
            assertEquals("", slot.accept(floatArrayOf(0f)))
            slot.close()
        }
    }
}
