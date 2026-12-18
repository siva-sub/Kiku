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
            if (marginal && rescan != null && confirmed(winners(rescan()))) return SpeechActivity.Simultaneous
            return SpeechActivity.Single
        }

        // Ignore ceil(8000 / 270) padded frames at each end. A 30-frame run cannot be a short bridge.
        private fun confirmed(labels: IntArray): Boolean {
            var run = 0
            for (i in 30 until labels.size - 30) {
                run = if (labels[i] >= 4) run + 1 else 0
                if (run >= 30) return true
            }
            return false
        }

        // A brief uncertain A → (A+B) → B handoff can be a speaker change, not a whole-turn mix.
        // Require two distinct stable single-speaker flanks (~810 ms each); preserve confident overlap.
        private fun shortBridge(labels: IntArray, scores: FloatArray, begin: Int, end: Int): Boolean {
            if (end - begin >= 30 || begin < 48 || end + 48 > labels.size) return false
            val a = labels[begin - 1]
            val b = labels[end]
            if (a !in 1..3 || b !in 1..3 || a == b) return false
            if ((1..48).any { labels[begin - it] != a || labels[end + it - 1] != b }) return false
            return (begin until end).none { scores[it * 7 + labels[it]] >= -0.223f } // p >= .8
        }
    }
}
