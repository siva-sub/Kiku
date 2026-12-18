package com.kiku.pipeline.diarize

import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.transcript.DiarizationTurn
import com.kiku.pipeline.transcript.TurnDiarizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ChunkedTurnProjection161Test {
    private fun samples(startMs: Long, endMs: Long): LongRange = startMs * 16 until endMs * 16

    private fun diarizer(vararg calls: List<DiarizationTurn>): TurnDiarizer {
        val batches = calls.iterator()
        return object : TurnDiarizer {
            override suspend fun turns(samples: FloatArray): List<DiarizationTurn> = batches.next()
        }
    }

    @Test
    fun `turns cross the chunk seam only through an explicit global link and respect the VAD and read extent`() = runBlocking {
        val reads = mutableListOf<Pair<Long, Int>>()
        val source = object : AudioSource {
            override val sampleCount = 3_200L
            override fun read(startSample: Long, count: Int): FloatArray {
                reads += startSample to count
                val length = if (startSample == 0L) count else 1_127
                return FloatArray(length) { (startSample + it).toFloat() }
            }
        }
        val turns = diarizer(
            listOf(DiarizationTurn(4, 0, 110)),
            listOf(DiarizationTurn(8, 0, Long.MAX_VALUE), DiarizationTurn(2, Long.MAX_VALUE, Long.MAX_VALUE))
        )
        val result = ChunkedTurnProjection161.project(
            source, listOf(samples(50, 205), samples(10, 45), samples(60, 150)), 1_600, turns
        ) { floatArrayOf(1f, 0f) }

        assertEquals(listOf(0L to 1_600, 1_600L to 1_600), reads)
        assertEquals(listOf(
            SpeakerSpan(10, 45, SpeakerLabel.Them),
            SpeakerSpan(50, 100, SpeakerLabel.Them),
            SpeakerSpan(100, 170, SpeakerLabel.Them)
        ), result)
    }

    @Test
    fun `without any embeddings overlapping distinct locals still yield overlap and other turns are unknown`() = runBlocking {
        val source = FloatArrayAudioSource(FloatArray(1_600) { it.toFloat() })
        val turns = diarizer(listOf(DiarizationTurn(4, 0, 90), DiarizationTurn(5, 30, 60)))
        val result = ChunkedTurnProjection161.project(source, listOf(samples(10, 100)), 1_600, turns)

        assertEquals(listOf(
            SpeakerSpan(10, 30, SpeakerLabel.Unknown),
            SpeakerSpan(30, 60, SpeakerLabel.Overlap),
            SpeakerSpan(60, 90, SpeakerLabel.Unknown)
        ), result)
    }

    @Test
    fun `duplicate local turns and contiguous different locals never count as simultaneous speech`() = runBlocking {
        val source = FloatArrayAudioSource(FloatArray(1_920) { it.toFloat() })
        val turns = diarizer(listOf(
            DiarizationTurn(1, 80, 120), DiarizationTurn(0, 10, 60), DiarizationTurn(0, 20, 80),
            DiarizationTurn(0, 10, 60), DiarizationTurn(9, 90, 90)
        ))
        val result = ChunkedTurnProjection161.project(
            source, listOf(samples(0, 120)), 1_920, turns
        ) { if (it.first() < 80 * 16) floatArrayOf(1f, 0f) else floatArrayOf(0f, 0f) }

        assertEquals(listOf(SpeakerSpan(10, 80, SpeakerLabel.Them), SpeakerSpan(80, 120, SpeakerLabel.Unknown)), result)
    }

    @Test
    fun `embeddings use only a bounded exclusive slice at original sample offsets`() = runBlocking {
        val source = FloatArrayAudioSource(FloatArray(96_000) { it.toFloat() })
        val turns = diarizer(listOf(DiarizationTurn(4, 0, 6_000), DiarizationTurn(8, 50, 130)))
        val inputs = mutableListOf<Triple<Float, Float, Int>>()
        val startSample = 131L * 16 + 3
        val result = ChunkedTurnProjection161.project(
            source, listOf(samples(0, 100), startSample until 90_001L), 96_000, turns
        ) { slice ->
            inputs += Triple(slice.first(), slice.last(), slice.size)
            floatArrayOf(1f, 0f)
        }

        val cap = TurnEmbeddingWindow.MAX_SAMPLES
        assertEquals(listOf(Triple(startSample.toFloat(), (startSample + cap - 1).toFloat(), cap)), inputs)
        assertEquals(listOf(
            SpeakerSpan(0, 50, SpeakerLabel.Them), SpeakerSpan(50, 100, SpeakerLabel.Overlap),
            SpeakerSpan(132, 5_625, SpeakerLabel.Them)
        ), result)
    }
}
