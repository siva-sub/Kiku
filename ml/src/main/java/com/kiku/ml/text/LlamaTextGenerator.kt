package com.kiku.ml.text

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The local rung of ADR-0010: a real llama.cpp note model, loaded only after the caller holds a
 * [ModelPackLease] (ADR-0005). Construction is lazy on purpose — opening this generator does not load a
 * single weight, so an app that opens the notes slot on first frame pays nothing until notes are requested.
 *
 * Every call clears the KV cache before and after decoding, so a gate call and a note call never share a
 * token. The sampler chain and grammar are rebuilt per call for the same reason.
 */
class LlamaTextGenerator private constructor(
    private val lease: ModelPackLease,
    private val modelFile: File,
    private val options: LlamaTextOptions,
    override val providerId: String,
    private val adapterFiles: Map<String, File> = emptyMap(),
) : TextGenerator {
    /** The local runtime does enforce GBNF, and says so explicitly for the provider picker and NotesGenerator. */
    val capabilities: TextCapabilities =
        TextCapabilities(
            grammar = GrammarSupport.GBNF,
            systemPrompt = true,
            streaming = true,
            typedSummary = false,
        )

    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var handle = 0L
    private var closed = false
    private var desiredAdapter: String? = null
    private var appliedAdapter: String? = null

    /**
     * Generate one bounded call. A prompt that does not fit is refused with
     * [TextFailure.PROMPT_OVERFLOW]; a deadline or token-cap stop returns the partial text with
     * [GeneratedText.complete] false, because the caller can still show it and must not treat it as whole.
     */
    override suspend fun generate(request: GenerationRequest): GeneratedText = generate(request, null)

    /**
     * Streaming variant. [onPartial] runs on the decode thread and receives only complete characters; a
     * token that ends mid-character is buffered until the rest arrives. The returned text is the same either
     * way.
     */
    suspend fun generate(
        request: GenerationRequest,
        onPartial: ((String) -> Unit)?,
    ): GeneratedText {
        validate(request)
        val startedNs = System.nanoTime()
        return runNative {
            checkOpen()
            ensureLoadedLocked()
            applyAdapterLocked()
            val decoder = Utf8TokenPieceDecoder()
            val listener =
                onPartial?.let { callback ->
                    { bytes: ByteArray ->
                        val complete = decoder.accept(bytes)
                        if (complete.isNotEmpty()) callback(complete)
                    }
                }
            val raw =
                LlamaNative.nativeGenerate(
                    handle = handle,
                    systemPrompt = request.system,
                    userPrompt = request.prompt,
                    grammar = request.grammar,
                    maxTokens = request.maxTokens,
                    deadlineMs = request.deadlineMs,
                    greedy = request.greedy,
                    onPartial = listener,
                )
            val status = LlamaNative.nativeLastStatus(handle)
            val tokenCount = LlamaNative.nativeLastTokenCount(handle)
            val tail = decoder.finish()
            if (tail.isNotEmpty()) onPartial?.invoke(tail)

            if (raw == null || status == NativeStatus.PROMPT_OVERFLOW || status == NativeStatus.ERROR) {
                throw failureFor(status, LlamaNative.nativeLastError(handle))
            }
            val text = raw.toString(Charsets.UTF_8)
            GeneratedText(
                text = text,
                providerId = providerId,
                tokenCount = tokenCount,
                durationMs = (System.nanoTime() - startedNs) / 1_000_000,
                complete = status == NativeStatus.ENDED,
            )
        }
    }

    override fun useAdapter(name: String): Boolean {
        if (!adapterFiles.containsKey(name)) return false
        desiredAdapter = name
        return true
    }

    /** Stop an in-flight call from another thread; it returns its partial text with `complete=false`. */
    fun cancel() {
        val current = handle
        if (current != 0L) LlamaNative.nativeCancel(current)
    }

    /** Context token count for the isolation test; 0 after every completed call. */
    internal fun contextTokensForTest(): Int =
        lock.withLock {
            if (handle == 0L) 0 else LlamaNative.nativeContextTokens(handle)
        }

    override fun close() {
        if (closed) return
        closed = true
        val current = handle
        if (current != 0L) LlamaNative.nativeCancel(current)
        // Waits for a decode already holding the lock. session_destroy then frees the model, never under it.
        lock.withLock {
            if (handle != 0L) {
                LlamaNative.nativeDestroy(handle)
                handle = 0L
            }
        }
        scope.cancel()
        runCatching { lease.close() }
    }

    private fun checkOpen() {
        if (closed) throw TextGenerationException(TextFailure.ALREADY_CLOSED, "generator_closed")
    }

    private fun applyAdapterLocked() {
        val wanted = desiredAdapter ?: return
        if (appliedAdapter == wanted) return
        val file = adapterFiles[wanted] ?: return
        if (!file.isFile) {
            throw TextGenerationException(
                TextFailure.MODEL_FILE_MISSING,
                "adapter $wanted is missing",
                safeCause = "adapter_missing"
            )
        }
        if (!LlamaNative.nativeSetLora(handle, file.absolutePath, 1.0f)) {
            throw TextGenerationException(
                TextFailure.ENGINE_ERROR,
                "adapter $wanted could not be applied",
                safeCause = "adapter_apply_failed"
            )
        }
        appliedAdapter = wanted
    }

    private fun ensureLoadedLocked() {
        if (handle != 0L) return
        if (!LlamaNative.available) {
            throw TextGenerationException(
                TextFailure.NATIVE_MISSING,
                "libkiku_llm.so is absent (${LlamaNative.loadFailure}); build with -Pkiku.native=true",
                safeCause = LlamaNative.loadFailure,
            )
        }
        val created =
            LlamaNative.nativeCreate(
                modelPath = modelFile.absolutePath,
                nCtx = options.nCtx,
                nThreads = options.threads,
                embeddings = false,
            )
        if (created == 0L) {
            throw createFailure(LlamaNative.nativeLastCreateError())
        }
        handle = created
    }

    private fun createFailure(reason: String): TextGenerationException {
        val code = reason.ifBlank { "model_load_failed" }
        val failure = when (code) {
            "backend_init_failed" -> TextFailure.BACKEND_INIT_FAILED
            "context_init_failed" -> TextFailure.CONTEXT_INIT_FAILED
            else -> TextFailure.MODEL_LOAD_FAILED
        }
        return TextGenerationException(failure, code, safeCause = code)
    }

    private fun validate(request: GenerationRequest) {
        checkOpen()
        require(request.prompt.isNotBlank()) { "prompt must not be blank" }
        require(request.maxTokens in 1..options.maxOutputTokens) {
            "maxTokens must be 1..${options.maxOutputTokens}, was ${request.maxTokens}"
        }
        require(request.deadlineMs in 1..600_000) {
            "deadlineMs must be 1..600000, was ${request.deadlineMs}"
        }
    }

    private fun failureFor(
        status: Int,
        reason: String,
    ): TextGenerationException =
        when {
            status == NativeStatus.PROMPT_OVERFLOW -> {
                TextGenerationException(
                    TextFailure.PROMPT_OVERFLOW,
                    "prompt_overflow",
                    safeCause = "prompt_overflow",
                )
            }

            reason == "grammar_invalid" -> {
                TextGenerationException(TextFailure.GRAMMAR_REJECTED, reason, safeCause = reason)
            }

            reason == "chat_template_missing" || reason == "chat_template_unparseable" -> {
                TextGenerationException(TextFailure.MODEL_LOAD_FAILED, reason, safeCause = reason)
            }

            else -> {
                val code = reason.ifEmpty { "native_error" }
                TextGenerationException(TextFailure.ENGINE_ERROR, code, safeCause = code)
            }
        }

    /**
     * Run the blocking native call off the caller's thread while keeping cancellation able to reach it.
     * The continuation is completed by the worker; cancellation sets the native abort flag first.
     */
    // Any failure from the native block (including CancellationException) must complete the continuation;
    // narrowing this catch would leave the caller suspended forever.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> runNative(block: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            val job =
                scope.launch {
                    if (!continuation.isActive) return@launch
                    try {
                        val value = lock.withLock(block)
                        if (continuation.isActive) continuation.resume(value)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            continuation.invokeOnCancellation {
                job.cancel()
                val current = handle
                if (current != 0L) LlamaNative.nativeCancel(current)
            }
        }

    companion object {
        /**
         * Validate the lease and the native library but load no model. The lease is owned by the returned
         * generator and closed with it, so a session's model bytes cannot be collected while decode runs.
         */
        suspend fun open(
            lease: ModelPackLease,
            options: LlamaTextOptions = LlamaTextOptions(),
        ): LlamaTextGenerator =
            withContext(Dispatchers.IO) {
                if (!LlamaNative.available) {
                    throw TextGenerationException(
                        TextFailure.NATIVE_MISSING,
                        "libkiku_llm.so is absent (${LlamaNative.loadFailure}); build with -Pkiku.native=true",
                        safeCause = LlamaNative.loadFailure,
                    )
                }
                // Notes and the cleanup model are both llama.cpp text runtimes; only their prompts differ.
                if (lease.pack.slot != SlotName.NOTES && lease.pack.slot != SlotName.DICTATION) {
                    throw TextGenerationException(
                        TextFailure.MODEL_SLOT_MISMATCH,
                        "text runtime needs slot ${SlotName.NOTES} or ${SlotName.DICTATION}, " +
                            "pack has ${lease.pack.slot}",
                        safeCause = "text_slot_required",
                    )
                }
                if (lease.pack.runtime != ModelRuntime.LLAMA_GGUF) {
                    throw TextGenerationException(
                        TextFailure.MODEL_SLOT_MISMATCH,
                        "notes runtime needs ${ModelRuntime.LLAMA_GGUF}, pack has ${lease.pack.runtime}",
                        safeCause = "llama_gguf_required",
                    )
                }
                val ggufs = lease.files.entries.filter { it.key.endsWith(".gguf") }
                val entry = ggufs.firstOrNull { !it.key.contains("lora", ignoreCase = true) }
                    ?: ggufs.firstOrNull()
                    ?: throw TextGenerationException(
                        TextFailure.MODEL_FILE_MISSING,
                        "pack has no .gguf artifact",
                        safeCause = "no_gguf_artifact",
                    )
                val adapters = ggufs.filter { it.key.contains("lora", ignoreCase = true) }
                    .associate { entry ->
                        val name = when {
                            entry.key.contains("tidy", ignoreCase = true) -> "tidy"
                            entry.key.contains("notes", ignoreCase = true) -> "live"
                            else -> entry.key.substringBeforeLast('.')
                        }
                        name to entry.value
                    }
                val file = entry.value
                if (!file.isFile || !file.canRead()) {
                    throw TextGenerationException(
                        TextFailure.MODEL_FILE_MISSING,
                        "missing model file ${file.name}",
                        safeCause = "model_file_unreadable",
                    )
                }
                val artifact = lease.pack.artifacts.firstOrNull { it.name == entry.key }
                if (artifact != null && file.length() != artifact.deliverable.downloadBytes) {
                    throw TextGenerationException(
                        TextFailure.MODEL_SIZE_MISMATCH,
                        "${file.name} is ${file.length()} bytes, catalogue says " +
                            "${artifact.deliverable.downloadBytes}",
                        safeCause = "model_size_mismatch",
                    )
                }
                LlamaTextGenerator(
                    lease = lease,
                    modelFile = file,
                    options = options,
                    providerId = LlamaModelIdentity.providerId(lease),
                    adapterFiles = adapters,
                )
            }
    }
}
