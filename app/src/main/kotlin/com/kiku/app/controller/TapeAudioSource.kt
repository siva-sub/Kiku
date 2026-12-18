package com.kiku.app.controller

import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.audio.PcmTape
import java.io.File

/** A random-access view of the retained capture, bounded by the caller's requested span. */
internal class TapeAudioSource(file: File) : AudioSource {
    private val tape = PcmTape(file)
    override val sampleCount: Long get() = tape.sampleCount()
    override fun read(startSample: Long, count: Int): FloatArray {
        val samples = tape.read(startSample, count)
        return FloatArray(samples.size) { samples[it] / 32768f }
    }
}
