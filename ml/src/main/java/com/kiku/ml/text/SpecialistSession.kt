package com.kiku.ml.text

import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File
import java.nio.charset.CharacterCodingException

/** Special tokens are part of the fixed template, never transcript/vocabulary data. */
private val controlTokens = listOf("\u0000", "<|", "|>", "<bos>", "<eos>", "<think>", "</think>")

internal fun String.isPromptContent(): Boolean =
    controlTokens.none { it in this }

/**
 * One bounded Dispatchers.IO call at a time; no detached loader or decode can outlive that call.
 * Closing during inference signals abort immediately. Only the worker may free a busy native handle.
 */
internal class SpecialistSession(
    private val model: File,
    private val adapter: File?,
    private val runtime: SpecialistRuntime,
    private val providerId: String,
    private val contextTokens: Int,
) : Closeable {
    private var loaded = false
    private var busy = false
    private var closed = false

    init {
        if (listOfNotNull(model, adapter).any { !it.isFile || !it.canRead() || it.length() == 0L }) {
            throw TextGenerationException(TextFailure.MODEL_FILE_MISSING, "specialist_file_unreadable")
        }
    }

    suspend fun generate(
        allowRejectedTurn: Boolean = false,
        buildRequest: () -> GenerationRequest,
    ): GeneratedText = withContext(Dispatchers.IO) {
        synchronized(this@SpecialistSession) {
            checkOpen()
            check(!busy) { "specialist_in_use" }
            busy = true
        }
        var completed = false
        try {
            val request = buildRequest()
            val result = withTimeoutOrNull(request.deadlineMs) {
                suspendCancellableCoroutine<GeneratedText> { continuation ->
                    // The JNI call blocks this worker. Cancellation must reach it from the cancelling thread.
                    continuation.invokeOnCancellation { close() }
                    continuation.resumeWith(runCatching { decode(request, allowRejectedTurn) })
                }
            } ?: throw TextGenerationException(TextFailure.DEADLINE, "specialist_deadline")
            completed = true
            result
        } finally {
            val release = synchronized(this@SpecialistSession) {
                busy = false
                if (!completed) closed = true
                closed
            }
            if (release) runtime.close()
        }
    }

    private fun decode(request: GenerationRequest, allowRejectedTurn: Boolean): GeneratedText {
        val started = System.nanoTime()
        checkOpen()
        if (!loaded) {
            runtime.load(model, contextTokens)
            checkOpen()
            if (adapter != null && !runtime.applyAdapter(adapter)) {
                throw TextGenerationException(TextFailure.ENGINE_ERROR, "adapter_apply_failed")
            }
            loaded = true
        }
        checkOpen()
        val result = runtime.generate(request)
        checkOpen()
        val text = if (allowRejectedTurn) result.reviewText() else result.completeText()
        return GeneratedText(
            text = text,
            providerId = providerId,
            tokenCount = result.tokenCount,
            durationMs = (System.nanoTime() - started) / 1_000_000,
            complete = text.isNotEmpty(),
        )
    }

    @Synchronized
    private fun checkOpen() {
        if (closed) throw TextGenerationException(TextFailure.ALREADY_CLOSED, "specialist_closed")
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            if (busy) {
                runtime.cancel()
                return
            }
        }
        runtime.close()
    }
}

internal class SpecialistOutput(val status: Int, val bytes: ByteArray?, val tokenCount: Int) {
    // The next native call clears the context. These outcomes affect the turn, not the loaded model.
    fun reviewText(): String = when (status) {
        NativeStatus.MAX_TOKENS, NativeStatus.PROMPT_OVERFLOW -> ""
        NativeStatus.ENDED -> validText().orEmpty()
        else -> completeText()
    }

    fun completeText(): String {
        if (status != NativeStatus.ENDED) throw when (status) {
            NativeStatus.DEADLINE -> TextGenerationException(TextFailure.DEADLINE, "specialist_deadline")
            NativeStatus.PROMPT_OVERFLOW -> TextGenerationException(TextFailure.PROMPT_OVERFLOW, "prompt_overflow")
            else -> TextGenerationException(TextFailure.ENGINE_ERROR, "specialist_incomplete")
        }
        return validText() ?: throw TextGenerationException(TextFailure.ENGINE_ERROR, "invalid_specialist_output")
    }

    private fun validText(): String? = try {
        bytes?.decodeToString(throwOnInvalidSequence = true)?.takeIf { it.isNotBlank() && it.isPromptContent() }
    } catch (_: CharacterCodingException) {
        null
    }
}
