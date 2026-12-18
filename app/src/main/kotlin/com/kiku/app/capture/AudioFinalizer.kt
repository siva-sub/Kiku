package com.kiku.app.capture

import com.kiku.core.Stream
import com.kiku.pipeline.audio.PcmTape
import java.io.File

/** Finalizes the two PCM tapes into the one audio file a session keeps. */
fun interface AudioFinalizer {
    fun finalizeAudio(me: PcmTape, them: PcmTape?, output: File): MuxOutcome
}

/**
 * [file] is non-null only when the container was written completely. On failure the reason is reported and the
 * caller retains the PCM tapes, so a crash in MediaCodec never costs the reader the recording.
 */
data class MuxOutcome(val file: File?, val failureReason: String?)
