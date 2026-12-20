package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.kiku.pipeline.asr.SpeechActivity
import java.io.File
import java.nio.FloatBuffer

/** Bidirectional segmentation on the buffered VAD turn, including its onset, before committing text. */
internal class OverlapDetector(model: File, private val retryNearMiss: Boolean = false) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(1)
        environment.createSession(model.absolutePath, options)
    }

    fun hasOverlap(pcm: FloatArray) = classify(pcm) == SpeechActivity.Simultaneous

    fun classify(pcm: FloatArray): SpeechActivity {
        if (pcm.size < 4_800) return SpeechActivity.Single
        val raw = scores(pcm)
        if (!retryNearMiss) return activity(raw)
        return activity(raw) {
            // Shift the bidirectional model’s context only. Never alter separation input or timestamps.
            scores(FloatArray(pcm.size + 16_000).also { pcm.copyInto(it, 8_000) })
        }
    }

    private fun scores(pcm: FloatArray): FloatArray {
        val shape = longArrayOf(1L, 1L, pcm.size.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(pcm), shape).use { tensor ->
            session.run(mapOf("input_values" to tensor)).use { outputs ->
                val tensorOut = outputs[0] as OnnxTensor
                check(tensorOut.info.shape.last() == 7L)
                val values = tensorOut.floatBuffer
                return FloatArray(values.remaining()).also { values.get(it) }
            }
        }
    }

    override fun close() = session.close()

    companion object {
        private const val FLANK = 48 // ~810 ms at 270 samples per frame
        private const val CONFIDENT = -0.223f // log p, p >= .8
        private const val POSSIBLE_PAIR = -1.609f // log p, p >= .2; permits a check, never a split
        private const val SHORT_SPAN = 234 // (4 s at 16 kHz - 991 receptive samples) / 270 + 1
        private const val PAD = 30 // ceil(8_000 / 270) frames at each end of a retry

        // pyannote: 270 samples / frame. 15 consecutive frames exceed 240 ms.
        fun detected(scores: FloatArray) = activity(scores) == SpeechActivity.Simultaneous

        private fun winners(scores: FloatArray): IntArray {
            require(scores.size % 7 == 0)
            return IntArray(scores.size / 7) { frame -> (0..6).maxBy { scores[frame * 7 + it] } }
        }

        fun activity(scores: FloatArray, rescan: (() -> FloatArray)? = null): SpeechActivity {
            val labels = winners(scores)
            var handoff: SpeechActivity.Handoff? = null
            var marginal = false
            var pos = 0
            while (pos < labels.size) {
                val begin = pos
                while (pos < labels.size && labels[pos] >= 4) pos++
                if (pos - begin in 12..14) marginal = true
                if (pos - begin >= 15) {
                    if (handoff != null || !shortBridge(labels, scores, begin, pos)) {
                        return SpeechActivity.Simultaneous
                    }
                    handoff = SpeechActivity.Handoff((begin + pos) * 270 / 2)
                }
                pos++
            }
            if (handoff != null) return handoff
            cleanHandoff(labels, scores)?.let { return it }
            if (rescan == null) return SpeechActivity.Single
            val overlap = when {
                marginal -> confirmed(winners(rescan()))
                labels.size <= SHORT_SPAN && sustainedPair(scores) -> sustainedPair(scores, winners(rescan()))
                else -> false
            }
            return if (overlap) SpeechActivity.Simultaneous else SpeechActivity.Single
        }

        // A runner-up pair can persist without winning a frame. Retry once on the same worker/session,
        // and require at least half a second of winning pairs aligned with the original evidence.
        private fun sustainedPair(scores: FloatArray, retry: IntArray? = null): Boolean {
            var run = 0
            for (frame in 0 until scores.size / 7) {
                val supported = (4..6).any { scores[frame * 7 + it] >= POSSIBLE_PAIR }
                val aligned = retry == null || (frame + PAD < retry.size - PAD && retry[frame + PAD] >= 4)
                run = if (supported && aligned) run + 1 else 0
                if (run >= 30) return true
            }
            return false
        }

        // Only one switch in the whole span. A pair, return or third voice cannot be cut into two solos.
        private fun cleanHandoff(labels: IntArray, scores: FloatArray): SpeechActivity.Handoff? {
            val first = labels.firstOrNull { it != 0 } ?: return null
            val next = labels.indexOfFirst { it != 0 && it != first }
            if (next < 0) return null
            val end = labels.indexOfLast { it == first } + 1
            val gap = next - end
            if (gap !in 0..30) return null // Stay inside the routed 512 ms quick pause.
            // A wider pause needs a second, half-overlapping window on each side. Reuse scores
            // rather than rerunning the model or comparing speaker indices across different spans.
            val stagger = if (gap > 14) FLANK / 2 else 0
            if (!stableFlanks(labels, end, next, FLANK + stagger)) return null
            if ((next until labels.size).any { labels[it] != 0 && labels[it] != labels[next] }) return null

            // Allow uncertainty right at the switch, but require ~675 ms of confident speech per flank.
            fun supported(start: Int) = (start until start + FLANK).count {
                scores[it * 7 + labels[it]] >= CONFIDENT
            } >= 40
            if (!supported(end - FLANK) || !supported(next)) return null
            if (stagger > 0 && (!supported(end - FLANK - stagger) || !supported(next + stagger))) return null
            return SpeechActivity.Handoff((end + next) * 270 / 2)
        }

        // A 30-frame run cannot be a short bridge.
        private fun confirmed(labels: IntArray): Boolean {
            var run = 0
            for (i in PAD until labels.size - PAD) {
                run = if (labels[i] >= 4) run + 1 else 0
                if (run >= 30) return true
            }
            return false
        }

        // A brief uncertain A → (A+B) → B handoff can be a speaker change, not a whole-turn mix.
        // Require two distinct stable single-speaker flanks (~810 ms each); preserve confident overlap.
        private fun shortBridge(labels: IntArray, scores: FloatArray, begin: Int, end: Int): Boolean {
            if (end - begin >= 30 || !stableFlanks(labels, begin, end)) return false
            return (begin until end).none { scores[it * 7 + labels[it]] >= CONFIDENT }
        }

        private fun stableFlanks(labels: IntArray, begin: Int, end: Int, width: Int = FLANK): Boolean {
            if (begin < width || end + width > labels.size) return false
            val a = labels[begin - 1]
            val b = labels[end]
            if (a !in 1..3 || b !in 1..3 || a == b) return false
            return (1..width).all { labels[begin - it] == a && labels[end + it - 1] == b }
        }
    }
}
