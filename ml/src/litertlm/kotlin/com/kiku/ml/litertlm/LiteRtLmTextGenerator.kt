package com.kiku.ml.litertlm

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.kiku.ml.optional.OptionalEngine
import com.kiku.ml.text.TextFailure
import com.kiku.ml.text.TextGenerationException
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * LFM3 text models through Google's LiteRT-LM runtime.
 *
 * The `.litertlm` file is a chat model with its own template; [Engine.createConversation] applies the system
 * instruction and thinking flag, so a notes request maps to one conversation turn. LFM3 thinks by default, which
 * is wrong for notes (the thought leaks or replaces the answer), so thinking is always disabled here. Greedy
 * requests use top-k 1 / temperature 0 like the llama.cpp cleanup and notes paths.
 *
 * Compiled only with `-Pkiku.litertlm=true`; the model itself is an optional download.
 */
class LiteRtLmTextGenerator(
    private val model: File,
    override val providerId: String = "lfm3-litertlm",
    private val maxNumTokens: Int = 4_096,
    private val threads: Int = 4,
    private val gpu: Boolean = false,
    private val cacheDir: File? = null,
    private val displayName: String = "LFM3 (LiteRT-LM)",
) : TextGenerator, OptionalEngine {

    override val id: String get() = "lfm3-litertlm"
    override val supportsGrammar: Boolean get() = false
    override val suggestedChunkChars: Int get() = 3_000
    private val lock = Mutex()
    private var engine: Engine? = null

    override suspend fun generate(request: GenerationRequest): GeneratedText = lock.withLock {
        if (!model.isFile) {
            throw TextGenerationException(
                TextFailure.MODEL_FILE_MISSING,
                "$displayName model missing: ${model.absolutePath}",
                safeCause = "model_file_missing"
            )
        }
        val started = System.nanoTime()
        val active = try {
            engine ?: Engine(
                EngineConfig(
                    modelPath = model.absolutePath,
                    backend = if (gpu) Backend.GPU() else Backend.CPU(threads, threads),
                    maxNumTokens = maxNumTokens,
                    cacheDir = (cacheDir ?: model.parentFile)?.absolutePath
                )
            ).also { it.initialize() }.also { engine = it }
        } catch (error: Exception) {
            throw TextGenerationException(
                TextFailure.BACKEND_INIT_FAILED,
                "$displayName failed to initialise: ${error::class.simpleName}",
                cause = error,
                safeCause = "litertlm_init_failed"
            )
        }
        val text = try {
            val conversation = active.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(request.system),
                    samplerConfig = sampler(request.greedy),
                    maxOutputToken = request.maxTokens,
                    thinkingConfig = ThinkingConfig(false, 0)
                )
            )
            try {
                val reply = conversation.sendMessage(request.prompt)
                reply.contents.contents
                    .filterIsInstance<Content.Text>()
                    .joinToString(separator = "") { it.text }
                    .trim()
            } finally {
                conversation.close()
            }
        } catch (error: Exception) {
            throw TextGenerationException(
                TextFailure.ENGINE_ERROR,
                "$displayName generation failed: ${error::class.simpleName}",
                cause = error,
                safeCause = "litertlm_generation_failed"
            )
        }
        if (text.isBlank()) {
            throw TextGenerationException(
                TextFailure.ENGINE_ERROR,
                "$displayName returned an empty answer",
                safeCause = "empty_output"
            )
        }
        GeneratedText(
            text = text,
            providerId = providerId,
            tokenCount = 0,
            durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
            complete = true
        )
    }

    private fun sampler(greedy: Boolean): SamplerConfig =
        if (greedy) SamplerConfig(1, 1.0, 0.0, 0) else SamplerConfig(40, 0.95, 0.7, 0)

    override fun isDownloaded(): Boolean = model.isFile

    override fun download(onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit) {
        onFinished(IllegalStateException("the LFM3 pack is downloaded through the Kiku model catalogue"))
    }

    override fun textGenerator(): TextGenerator = this

    override fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}
