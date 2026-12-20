package com.kiku.ml.text

import com.kiku.pipeline.text.GenerationRequest
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Native lifetime of one pass. Only [cancel] may race a blocking operation. */
internal interface SpecialistRuntime : Closeable {
    fun load(model: File, contextTokens: Int)
    fun applyAdapter(adapter: File): Boolean
    fun generate(request: GenerationRequest): SpecialistOutput
    fun cancel()
}

/** The same CPU backend as regular notes, but with a complete, already formatted UTF-8 prompt. */
internal class NativeSpecialistRuntime : SpecialistRuntime {
    private val cancelled = AtomicBoolean()
    @Volatile private var handle = 0L

    override fun load(model: File, contextTokens: Int) {
        if (!LlamaNative.available) throw TextGenerationException(TextFailure.NATIVE_MISSING, "native_missing")
        handle = LlamaNative.nativeCreatePreformatted(
            model.absolutePath, contextTokens, LlamaTextOptions().threads, cancelled,
        )
        if (handle == 0L) throw TextGenerationException(TextFailure.MODEL_LOAD_FAILED, "specialist_load_failed")
    }

    override fun applyAdapter(adapter: File): Boolean = LlamaNative.nativeSetLora(handle, adapter.absolutePath, 1f)

    override fun generate(request: GenerationRequest): SpecialistOutput {
        val bytes = LlamaNative.nativeGeneratePreformatted(
            handle, request.prompt.encodeToByteArray(), request.grammar.encodeToByteArray(),
            request.maxTokens, request.deadlineMs,
        )
        if (LlamaNative.nativeLastError(handle) == "grammar_invalid") {
            throw TextGenerationException(TextFailure.GRAMMAR_REJECTED, "grammar_invalid")
        }
        return SpecialistOutput(LlamaNative.nativeLastStatus(handle), bytes, LlamaNative.nativeLastTokenCount(handle))
    }

    override fun cancel() {
        cancelled.set(true)
        if (handle != 0L) LlamaNative.nativeCancel(handle)
    }

    override fun close() {
        if (handle != 0L) LlamaNative.nativeDestroy(handle)
        handle = 0L
    }
}
