package com.kiku.ml.speech

import java.io.File

internal interface SpeechSeparator : AutoCloseable {
    /** Split normalized 16 kHz mono PCM on the replay worker, without modifying the mixture. */
    fun separate(samples: FloatArray): List<FloatArray>
}

/** Keep only one separator resident per replay worker. Switching and closing wait for inference. */
internal class ReplaySeparators : AutoCloseable {
    private var selected: (() -> SpeechSeparator)? = null
    private var active: SpeechSeparator? = null
    private var closed = false

    /** Bind once per graph. Reuse consecutive calls but unload before trying another graph. */
    fun route(open: () -> SpeechSeparator): (FloatArray) -> List<FloatArray> = { samples ->
        synchronized(this) {
            check(!closed) { "Replay separators are closed" }
            if (selected !== open) {
                release()
                active = open()
                selected = open
            }
            checkNotNull(active).separate(samples)
        }
    }

    /** Out-of-range turns must not evict a warm SepFormer session. */
    fun short(model: File?, open: (File) -> ShortSeparator): ((FloatArray) -> List<FloatArray>)? {
        if (model == null) return null
        val separate = route { open(model) }
        return { if (it.size in ShortSeparator.SUPPORTED) separate(it) else emptyList() }
    }

    private fun release() {
        val previous = active
        active = null
        selected = null
        previous?.close()
    }

    @Synchronized
    override fun close() {
        closed = true
        release()
    }
}
