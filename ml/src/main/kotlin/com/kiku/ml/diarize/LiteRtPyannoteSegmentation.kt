package com.kiku.ml.diarize

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.Environment
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.diarize.BoundedAudioSource
import com.kiku.pipeline.diarize.LocalSpeakerTurn
import com.kiku.pipeline.diarize.PyannoteFrame
import com.kiku.pipeline.diarize.PyannotePowerset
import com.kiku.pipeline.diarize.PyannoteTurnAccumulator
import java.io.File
import kotlin.math.ceil

/**
 * pyannote-segmentation-3.0's streaming LiteRT export for the catalogue's DIARIZATION pack.
 *
 * The pinned model card defines the contract exactly:
 * - audio `[1, 1, 16000]` (one second at 16 kHz);
 * - LSTM state `[2, 8, 1, 128]`, zeros on the first chunk and fed back from the previous chunk;
 * - posteriors `[1, 56, 7]`, the seven-class powerset over up to three local speakers;
 * - next state `[2, 8, 1, 128]`.
 *
 * State is carried across the whole session, which is what makes the 1-second chunks one continuous
 * segmentation stream. The last partial second is zero-padded only for the model and its outputs beyond the
 * real audio are discarded. Local speakers are stitched into turns by [PyannoteTurnAccumulator]; global
 * identities are [LiteRtDiarization]'s embedding-clustering step, not this class's.
 *
 * [turns] reads either an in-memory array or a random-access [AudioSource]. The source overload never holds
 * more than one second of PCM at a time, so a long meeting is bounded by its turn list, not its duration.
 *
 * Runs on the offline worker. Not thread-safe.
 */
class LiteRtPyannoteSegmentation(
    private val model: File,
    private val accelerator: Accelerator = Accelerator.CPU,
    private val numThreads: Int = 2,
    private val environment: Environment? = null,
    private val displayName: String = "pyannote segmentation 3.0 LiteRT",
) : AutoCloseable {

    private val runner = LiteRtTensorRunner(model, accelerator, numThreads, environment)

    fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        runner.prepare({ onStatus("$displayName: $it") }, onProgress)
        require(runner.inputShapes.size == 2) { "$displayName expects audio + lstm state inputs" }
        require(runner.outputShapes.size == 2) { "$displayName expects posteriors + next state outputs" }
        require(runner.outputShapes.any { it.elementCount() == POSTERIOR_SIZE }) {
            "$displayName has no 1x56x7 posterior output: ${runner.outputShapes.joinToString { it.joinToString() }}"
        }
        require(runner.outputShapes.any { it.elementCount() == STATE_SIZE }) {
            "$displayName has no 2x8x1x128 state output: ${runner.outputShapes.joinToString { it.joinToString() }}"
        }
        require(runner.inputShapes[0].contentEquals(AUDIO_SHAPE)) {
            "$displayName audio input is ${runner.inputShapes[0].joinToString()}, expected 1x1x16000"
        }
        require(runner.inputShapes[1].contentEquals(STATE_SHAPE)) {
            "$displayName state input is ${runner.inputShapes[1].joinToString()}, expected 2x8x1x128"
        }
    }

    /** Segment [samples] into local speaker turns with absolute millisecond times. */
    fun turns(samples: FloatArray): List<LocalSpeakerTurn> {
        if (samples.isEmpty()) return emptyList()
        val reader = StreamingTurnReader()
        var offset = 0
        while (offset < samples.size) {
            val length = minOf(CHUNK_SIZE, samples.size - offset)
            reader.accept(samples, offset, length)
            offset += length
        }
        return reader.finish()
    }

    /**
     * Segment a random-access [source] one 16 kHz second at a time.
     *
     * Each read is capped by [BoundedAudioSource], the LSTM state flows across chunks, and cancellation is
     * checked between chunks. The returned turns are absolute and sorted by start time, so a caller can feed
     * them to global clustering in first-heard order.
     */
    suspend fun turns(source: AudioSource): List<LocalSpeakerTurn> {
        if (source.sampleCount <= 0L) return emptyList()
        val bounded = BoundedAudioSource(source, CHUNK_SIZE)
        val reader = StreamingTurnReader()
        bounded.readChunks(CHUNK_SIZE) { _, samples -> reader.accept(samples, 0, samples.size) }
        return reader.finish()
    }

    override fun close() = runner.close()

    /** One model stream: the LSTM state and open turns survive every accepted chunk. */
    private inner class StreamingTurnReader {
        private var state = FloatArray(STATE_SIZE)
        private var frameBase = 0
        private val accumulator = PyannoteTurnAccumulator()

        fun accept(samples: FloatArray, offset: Int, length: Int) {
            require(length in 1..CHUNK_SIZE) { "a chunk must hold 1..$CHUNK_SIZE samples, got $length" }
            val audio = FloatArray(CHUNK_SIZE)
            System.arraycopy(samples, offset, audio, 0, length)
            val outputs = runner.run(listOf(audio, state))
            val posteriors = outputs.first { it.size == POSTERIOR_SIZE }
            state = outputs.first { it.size == STATE_SIZE }
            val keptFrames = minOf(
                PyannotePowerset.FRAMES_PER_CHUNK,
                ceil(length.toDouble() * PyannotePowerset.FRAMES_PER_CHUNK / CHUNK_SIZE).toInt()
            )
            val frames = PyannotePowerset.activeFrames(posteriors, keptFrames).map {
                PyannoteFrame(frameBase + it.index, it.speakers)
            }
            accumulator.accept(frames)
            frameBase += PyannotePowerset.FRAMES_PER_CHUNK
        }

        fun finish(): List<LocalSpeakerTurn> = accumulator.finish()
    }

    private companion object {
        const val CHUNK_SIZE = 16_000
        const val STATE_SIZE = 2 * 8 * 1 * 128
        val AUDIO_SHAPE = intArrayOf(1, 1, 16_000)
        val STATE_SHAPE = intArrayOf(2, 8, 1, 128)
        val POSTERIOR_SHAPE = intArrayOf(1, 56, 7)
        const val POSTERIOR_SIZE = 56 * 7

        fun IntArray.elementCount(): Int = fold(1) { total, dimension -> total * dimension }
    }
}
