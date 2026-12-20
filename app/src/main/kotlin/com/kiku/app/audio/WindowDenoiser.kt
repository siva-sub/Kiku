package com.kiku.app.audio

import com.kiku.ml.audio.AudioGraph
import com.kiku.ml.audio.AudioWindow
import kotlin.math.roundToInt

// FRCRN_SE_16K export, 2026-12-20: retain [3840, 28160), excluding edge artifacts on each side.
private const val MARGIN = 3_840
internal val maxCleanupLag = AudioGraph.FRCRN.samples - MARGIN - 1

/**
 * One named mic or saved-audio worker owns the frame and session. NearField emits the previous
 * 256 samples. Offline FRCRN instead needs symmetric context and returns its own gain-restored
 * waveform; advance by the retained center only. Neither mode mixes raw speech back in.
 */
internal class WindowDenoiser(graph: AudioGraph, open: () -> AudioWindow) : MicDenoiser {
    private val frame = FloatArray(graph.samples)
    private val margin = if (graph == AudioGraph.FRCRN) MARGIN else 0
    private val stride = frame.size - 2 * margin
    private var priming = graph == AudioGraph.NEAR_FIELD
    private val lookahead = if (priming) frame.size else margin
    private var buffered = margin
    private var pending = 0
    private var finished = false
    private val model = nativeCall(open)

    override fun process(samples: ShortArray): ShortArray {
        check(!finished)
        pending += samples.size
        val ready = (pending - lookahead).coerceAtLeast(0) / stride
        val output = ShortArray(ready * stride)
        var offset = 0
        var written = 0
        while (offset < samples.size) {
            val count = minOf(frame.size - buffered, samples.size - offset)
            for (i in 0 until count) frame[buffered + i] = samples[offset + i] / 32768f
            buffered += count
            offset += count
            if (buffered == frame.size) written += step(output, written)
        }
        check(written == output.size)
        pending -= written
        return output
    }

    override fun finish(): ShortArray = finish {}

    override fun finish(checkActive: () -> Unit): ShortArray {
        check(!finished)
        finished = true
        val output = ShortArray(pending)
        var written = 0
        while (written < pending) {
            checkActive()
            frame.fill(0f, buffered)
            written += step(output, written)
        }
        return output
    }

    private fun step(output: ShortArray, offset: Int): Int {
        val estimate = nativeCall { model.run(frame) }
        check(estimate.size == frame.size && estimate.all { it.isFinite() }) { "Invalid audio estimate" }
        buffered = frame.size - stride
        if (priming) {
            priming = false
            return 0
        }
        val count = minOf(stride, output.size - offset)
        for (i in 0 until count) {
            val pcm = estimate[margin + i].coerceIn(-1f, 1f) * 32768f
            output[offset + i] = pcm.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        if (buffered > 0) frame.copyInto(frame, 0, stride)
        return count
    }

    override fun close() {
        finished = true
        nativeCall { model.close() }
    }

    private inline fun <T> nativeCall(call: () -> T): T = try {
        call()
    } catch (failure: LinkageError) {
        throw IllegalStateException("Audio runtime unavailable", failure)
    }
}
