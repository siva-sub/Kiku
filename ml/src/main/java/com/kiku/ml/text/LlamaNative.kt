package com.kiku.ml.text

import java.util.concurrent.atomic.AtomicBoolean

/**
 * The JNI boundary, and the only place a native method name appears. Every method here has a matching
 * symbol in `ml/src/main/cpp/kiku_jni.cpp`; [available] is false when the APK was built without the
 * native target, and callers then fail with [TextFailure.NATIVE_MISSING] instead of an UnsatisfiedLinkError.
 */
internal object LlamaNative {
    private val nativeLoad: Result<Unit> = runCatching { System.loadLibrary("kiku_llm") }

    val available: Boolean get() = nativeLoad.isSuccess

    val loadFailure: String?
        get() = describeLoadFailure(nativeLoad.exceptionOrNull())

    /**
     * Keep the loader's actionable reason (the missing library name and search path) but flatten it to one
     * bounded line. A loader message contains no prompt, transcript or model output.
     */
    internal fun describeLoadFailure(error: Throwable?): String? {
        if (error == null) return null
        val name = error::class.simpleName ?: "UnsatisfiedLinkError"
        val message = error.message
            ?.replace(Regex("[\\r\\n\\t]+"), " ")
            ?.trim()
            ?.take(MAX_LOAD_FAILURE_CHARS)
        return if (message.isNullOrEmpty()) name else "$name: $message"
    }

    private const val MAX_LOAD_FAILURE_CHARS = 200

    /** Returns 0 on failure; [nativeLastCreateError] then names the cause. */
    external fun nativeCreate(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        embeddings: Boolean,
    ): Long

    /** No Jinja, no automatic BOS/EOS. Allow cancellation while llama.cpp still loads the tensors. */
    external fun nativeCreatePreformatted(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        cancelled: AtomicBoolean,
    ): Long

    external fun nativeLastCreateError(): String

    /** Apply a llama.cpp LoRA adapter; false when the adapter is unreadable or incompatible. */
    external fun nativeSetLora(handle: Long, path: String, scale: Float): Boolean

    /** Raw UTF-8 token bytes; may split a multi-byte character at any token boundary. */
    external fun nativeGenerate(
        handle: Long,
        systemPrompt: String,
        userPrompt: String,
        grammar: String,
        maxTokens: Int,
        deadlineMs: Long,
        greedy: Boolean,
        onPartial: ((ByteArray) -> Unit)?,
    ): ByteArray?

    /** Greedy, template-free pass. Byte arrays preserve supplementary characters across JNI. */
    external fun nativeGeneratePreformatted(
        handle: Long,
        prompt: ByteArray,
        grammar: ByteArray,
        maxTokens: Int,
        deadlineMs: Long,
    ): ByteArray?

    external fun nativeCancel(handle: Long)

    external fun nativeLastStatus(handle: Long): Int

    external fun nativeLastTokenCount(handle: Long): Int

    external fun nativeContextTokens(handle: Long): Int

    external fun nativeLastError(handle: Long): String

    external fun nativeEmbed(
        handle: Long,
        text: String,
    ): FloatArray?

    external fun nativeDestroy(handle: Long)
}

/** Mirrors `kiku::GenerationStatus` in llama_runtime.hpp; the two lists are edited together. */
internal object NativeStatus {
    const val OK = 0
    const val ENDED = 1
    const val MAX_TOKENS = 2
    const val DEADLINE = 3
    const val CANCELLED = 4
    const val PROMPT_OVERFLOW = 5
    const val ERROR = 6
}
