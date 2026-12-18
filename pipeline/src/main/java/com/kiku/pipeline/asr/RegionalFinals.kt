package com.kiku.pipeline.asr

import kotlinx.coroutines.CancellationException

/** One optional decoder per meeting, entered only on the serialized replay worker. */
class RegionalFinals(
    private val transcribe: suspend (FloatArray) -> String,
    private val warn: (String) -> Unit,
    val verifier: SelectiveVerifier? = null
) {
    private var failed = false

    @Suppress("TooGenericExceptionCaught") // The offline decoder is optional; preserve working live text.
    internal suspend fun retry(live: LiveSegment, pcm: FloatArray): LiveSegment {
        if (failed) return live
        return try {
            val final = transcribe(pcm).trim()
            if (final.isEmpty()) live else live.copy(text = final)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failed = true
            warn("Regional replay unavailable (${failure.javaClass.simpleName}); keeping live speech")
            live
        }
    }
}
