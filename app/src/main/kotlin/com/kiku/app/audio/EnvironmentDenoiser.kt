package com.kiku.app.audio

import android.content.Context
import com.kiku.ml.audio.EnvironmentModel

/** One bounded model call per block on the mic worker, never on the AudioRecord thread. */
internal class EnvironmentDenoiser private constructor(private val model: EnvironmentModel) : MicDenoiser {
    private val stream = EnvironmentStream()

    override fun process(samples: ShortArray): ShortArray {
        if (samples.size <= EnvironmentStream.BLOCK) return block(samples)
        val result = ShortArray(samples.size + EnvironmentStream.BLOCK)
        var used = 0
        for (offset in samples.indices step EnvironmentStream.BLOCK) {
            val next = block(samples.copyOfRange(offset, minOf(samples.size, offset + EnvironmentStream.BLOCK)))
            next.copyInto(result, used)
            used += next.size
        }
        return result.copyOf(used)
    }

    private fun block(raw: ShortArray): ShortArray {
        if (raw.isEmpty()) return raw
        stream.enqueue(raw)
        return stream.accept(model.run(FloatArray(raw.size) { raw[it] / 32768f }))
    }

    override fun finish(): ShortArray {
        val tail = stream.accept(model.run(FloatArray(EnvironmentStream.LOOKAHEAD))) + stream.accept(model.flush())
        check(stream.complete) { "Noise reduction returned incomplete audio" }
        return tail
    }

    override fun close() = model.close()

    companion object {
        fun open(context: Context): MicDenoiser? = EnvironmentModel.open(context.assets)?.let(::EnvironmentDenoiser)
    }
}
