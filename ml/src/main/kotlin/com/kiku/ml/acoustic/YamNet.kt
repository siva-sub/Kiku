package com.kiku.ml.acoustic

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.tensorflow.lite.DataType
import org.tensorflow.lite.InterpreterApi

/** MediaPipe YAMNet v1. Pinned I/O and Android evidence: docs/verification/hf-acoustic-models.md, 2026-12-18. */
internal class YamNet(graph: File) : AcousticModel {
    private val input = ByteBuffer.allocateDirect(WINDOW * 4).order(ByteOrder.nativeOrder())
    private val output = arrayOf(FloatArray(521))
    private val model = InterpreterApi.create(graph, InterpreterApi.Options().setNumThreads(1))

    init {
        var ready = false
        try {
            model.allocateTensors()
            val source = model.getInputTensor(0)
            val target = model.getOutputTensor(0)
            require(source.dataType() == DataType.FLOAT32 && source.shape().contentEquals(intArrayOf(WINDOW)))
            require(target.dataType() == DataType.FLOAT32 && target.shape().contentEquals(intArrayOf(1, 521)))
            ready = true
        } finally {
            if (!ready) model.close()
        }
    }

    override fun predict(pcm: FloatArray): FloatArray {
        input.rewind()
        input.asFloatBuffer().put(pcm)
        model.run(input, output)
        return output[0]
    }

    override fun close() = model.close()

    companion object {
        const val WINDOW = 15_600
        private const val HOP = 7_680
        // Only direct event classes from the embedded 521-label file; no speech, age or identity labels.
        private val labels = mapOf(
            6 to "shouting", 12 to "whispering", 13 to "laughter", 23 to "sighing",
            36 to "breathing", 39 to "gasping", 42 to "coughing", 43 to "throat clearing",
            44 to "sneezing", 48 to "footsteps", 62 to "applause", 132 to "music"
        )

        /** Scan on the caller’s serialized worker, bounding each native call to 975 ms of audio. */
        fun events(model: AcousticModel, pcm: FloatArray, checkCancelled: () -> Unit): List<AcousticEvent> {
            val found = mutableListOf<AcousticEvent>()
            val last = mutableMapOf<Int, Int>()
            val limit = pcm.size - WINDOW
            var start = 0
            while (true) {
                checkCancelled()
                val row = model.predict(FloatArray(WINDOW) { pcm[start + it].coerceIn(-1f, 1f) })
                require(row.size == 521 && row.all { it in 0f..1f })
                for ((index, kind) in labels) {
                    val score = row[index]
                    if (score < .5f) continue
                    val begin = start / 16L
                    val end = (start + WINDOW) / 16L
                    val previous = last[index]
                    if (previous != null && found[previous].endMs >= begin) {
                        val old = found[previous]
                        found[previous] = old.copy(endMs = end, score = maxOf(old.score, score))
                    } else {
                        last[index] = found.size
                        found += AcousticEvent(kind, begin, end, score)
                    }
                }
                if (start == limit) break
                start = minOf(start + HOP, limit) // Cover the real tail without zero-padding or shifting timestamps.
            }
            return found
        }
    }
}
