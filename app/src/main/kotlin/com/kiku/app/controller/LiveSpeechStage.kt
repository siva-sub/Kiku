package com.kiku.app.controller

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Owned by the single transcription worker. Drain only after its buffered speech children have joined. */
internal class LiveSpeechStage(private val endSession: suspend () -> Unit) : AutoCloseable {
    var live: LiveRuntimes? = null
    var voices: VoiceAttribution? = null
    private var tape: AutoCloseable? = null

    /** The terminal input poll releases its filter. Only the work tape may outlive the live model lane. */
    suspend fun <T> transcribe(
        openInput: () -> AutoCloseable?,
        interrupt: () -> Unit,
        listen: suspend CoroutineScope.() -> T
    ): T {
        val input = openInput()
        var finished = false
        try {
            val result = coroutineScope(listen)
            tape = input
            finished = true
            return result
        } finally {
            releaseInput(input, finished, interrupt)
        }
    }

    private suspend fun releaseInput(input: AutoCloseable?, finished: Boolean, interrupt: () -> Unit) {
        try {
            // Stop recording promptly and release an unflushed filter before waiting for assistance.
            if (!finished) input.use { interrupt() }
        } finally {
            drain()
        }
    }

    private suspend fun drain() {
        try {
            // The live reservation also covers the speaker embedder. Return it last.
            live.use { voices?.close() }
        } finally {
            live = null
            voices = null
            // Draining suspended producers must finish even if the recording or import was cancelled.
            withContext(NonCancellable) { endSession() }
        }
    }

    override fun close() { tape?.close() }
}

/** On the final worker, return the recognizer, files and fit budget before opening the text model. */
internal suspend fun FinalRuntime.decodeAndClean(
    cleanup: CleanupStage,
    decode: suspend (FinalRuntime) -> LiveFinalCoverage146.Batch
): LiveFinalCoverage146.Batch {
    val decoded = use {
        currentCoroutineContext().ensureActive()
        decode(it)
    }
    return decoded.copy(lines = cleanup.apply(decoded.lines))
}
