package com.kiku.ml.embedding

import com.kiku.core.SlotName
import com.kiku.ml.text.LlamaModelIdentity
import com.kiku.ml.text.LlamaNative
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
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
import kotlin.math.sqrt

/**
 * The embedding slot of ADR-0013: a real EmbeddingGemma-2 GGUF through llama.cpp, returning L2-normalised
 * vectors. The model is loaded lazily from a [ModelPackLease]; without a lease there is no load, and without
 * the native library [open] fails so the caller can use BM25 (ADR-0009).
 *
 * The sequence is mean-pooled by llama.cpp from the model's own `pooling_type` metadata (EmbeddingGemma Q8_0
 * declares MEAN and 768 output dimensions), then normalised here because cosine retrieval must not depend on
 * the model's raw norm.
 */
class LlamaTextEmbedder private constructor(
    private val lease: ModelPackLease,
    private val modelFile: File,
    private val options: LlamaEmbeddingOptions,
    val providerId: String,
) : AutoCloseable {
    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var handle = 0L
    private var closed = false

    /** Unit vector for [text]; throws rather than returning a zero or truncated vector. */
    suspend fun embed(text: String): FloatArray {
        require(text.isNotBlank()) { "text must not be blank" }
        return runNative {
            checkOpen()
            ensureLoadedLocked()
            val raw = LlamaNative.nativeEmbed(handle, text)
            val error = if (raw == null) LlamaNative.nativeLastError(handle) else ""
            val vector = raw ?: throw embeddingFailure(error)
            val normalized = normalize(vector)
            if (normalized.isEmpty()) throw EmbeddingException(EmbeddingFailure.EMPTY_VECTOR, "zero_norm")
            normalized
        }
    }

    /** Stop an in-flight embedding call. The call then throws [EmbeddingFailure.ENGINE_ERROR]. */
    fun cancel() {
        val current = handle
        if (current != 0L) LlamaNative.nativeCancel(current)
    }

    override fun close() {
        if (closed) return
        closed = true
        val current = handle
        if (current != 0L) LlamaNative.nativeCancel(current)
        lock.withLock {
            if (handle != 0L) {
                LlamaNative.nativeDestroy(handle)
                handle = 0L
            }
        }
        scope.cancel()
        runCatching { lease.close() }
    }

    private fun embeddingFailure(error: String): EmbeddingException =
        when (error) {
            "embedding_input_out_of_range" -> {
                EmbeddingException(
                    EmbeddingFailure.INPUT_TOO_LONG,
                    "embedding input exceeds ${options.nCtx} tokens",
                )
            }

            else -> {
                EmbeddingException(EmbeddingFailure.ENGINE_ERROR, error.ifEmpty { "embedding_failed" })
            }
        }

    private fun normalize(raw: FloatArray): FloatArray {
        var sum = 0.0
        for (value in raw) {
            if (!value.isFinite()) throw EmbeddingException(EmbeddingFailure.ENGINE_ERROR, "non_finite_embedding")
            sum += value.toDouble() * value.toDouble()
        }
        val norm = sqrt(sum)
        if (norm < 1e-12) return FloatArray(0)
        return FloatArray(raw.size) { index -> (raw[index] / norm).toFloat() }
    }

    private fun checkOpen() {
        if (closed) throw EmbeddingException(EmbeddingFailure.ALREADY_CLOSED, "embedder_closed")
    }

    private fun ensureLoadedLocked() {
        if (handle != 0L) return
        if (!LlamaNative.available) {
            throw EmbeddingException(
                EmbeddingFailure.NATIVE_MISSING,
                "libkiku_llm.so is absent (${LlamaNative.loadFailure}); build with -Pkiku.native=true",
            )
        }
        val created =
            LlamaNative.nativeCreate(
                modelPath = modelFile.absolutePath,
                nCtx = options.nCtx,
                nThreads = options.threads,
                embeddings = true,
            )
        if (created == 0L) {
            throw EmbeddingException(EmbeddingFailure.MODEL_LOAD_FAILED, LlamaNative.nativeLastCreateError())
        }
        handle = created
    }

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
         * Validate the lease and native library but load no weights. The lease is owned by the embedder and
         * closed with it.
         */
        suspend fun open(
            lease: ModelPackLease,
            options: LlamaEmbeddingOptions = LlamaEmbeddingOptions(),
        ): LlamaTextEmbedder =
            withContext(Dispatchers.IO) {
                if (!LlamaNative.available) {
                    throw EmbeddingException(
                        EmbeddingFailure.NATIVE_MISSING,
                        "libkiku_llm.so is absent (${LlamaNative.loadFailure}); build with -Pkiku.native=true",
                    )
                }
                if (lease.pack.slot != SlotName.EMBEDDING) {
                    throw EmbeddingException(
                        EmbeddingFailure.MODEL_SLOT_MISMATCH,
                        "embedding runtime needs slot ${SlotName.EMBEDDING}, pack has ${lease.pack.slot}",
                    )
                }
                if (lease.pack.runtime != ModelRuntime.LLAMA_GGUF) {
                    throw EmbeddingException(
                        EmbeddingFailure.MODEL_SLOT_MISMATCH,
                        "embedding runtime needs ${ModelRuntime.LLAMA_GGUF}, pack has ${lease.pack.runtime}",
                    )
                }
                val entry = LlamaModelIdentity.ggufArtifact(lease)
                    ?: throw EmbeddingException(EmbeddingFailure.MODEL_FILE_MISSING, "pack has no .gguf artifact")
                val file = entry.value
                if (!file.isFile || !file.canRead()) {
                    throw EmbeddingException(EmbeddingFailure.MODEL_FILE_MISSING, "missing model file ${file.name}")
                }
                val artifact = lease.pack.artifacts.firstOrNull { it.name == entry.key }
                if (artifact != null && file.length() != artifact.deliverable.downloadBytes) {
                    throw EmbeddingException(
                        EmbeddingFailure.MODEL_SIZE_MISMATCH,
                        "${file.name} is ${file.length()} bytes, catalogue says " +
                            "${artifact.deliverable.downloadBytes}",
                    )
                }
                LlamaTextEmbedder(
                    lease = lease,
                    modelFile = file,
                    options = options,
                    providerId = LlamaModelIdentity.providerId(lease),
                )
            }
    }
}
