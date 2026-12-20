package com.kiku.app.controller

import com.kiku.ml.speech.SileroVad
import com.kiku.pipeline.asr.VadChunkClassifier

internal suspend fun SileroVad.withQuietOnsets(owned: MutableList<SileroVad>, status: (String) -> Unit): QuietSpeech {
    val soft = fork()
    owned += soft
    soft.prepare({ status(it) }, {})
    return QuietSpeech(this, soft)
}

/** A second Silero state listens for quiet onsets, never replacing the original audio or its votes. */
internal class QuietSpeech(
    private val primary: VadChunkClassifier, private val quiet: VadChunkClassifier
) : VadChunkClassifier {
    private var scratch = FloatArray(0)

    override fun isSpeech(chunk: FloatArray): Boolean {
        if (scratch.size != chunk.size) scratch = FloatArray(chunk.size)
        // A distant microphone can deliver peaks below 0.01. Bound gain on transients and
        // leave the quiet path running through louder turns so its recurrent state stays current.
        val peak = chunk.fold(0f) { level, value -> maxOf(level, kotlin.math.abs(value)) }
        val gain = (0.2f / peak.coerceAtLeast(0.001f)).coerceIn(6f, 24f)
        for (i in chunk.indices) scratch[i] = (chunk[i] * gain).coerceIn(-1f, 1f)
        val original = primary.isSpeech(chunk)
        val soft = quiet.isSpeech(scratch)
        // Ignore clipped or virtually silent input on the secondary path. Both clocks keep advancing.
        return original || (soft && peak in (5f / 32768)..0.16f)
    }
}
