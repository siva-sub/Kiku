package com.kiku.ml.text

import android.content.Context
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * ADR-0010 rung 1: the system model on a device that exposes one through AICore.
 *
 * Capability is checked with the real `Summarizer.checkFeatureStatus()` and `downloadFeature` is never
 * called, so this is a zero-download rung. When the device is not AVAILABLE the factory returns null and
 * the caller moves to the local model or the transcript-only outcome; an unavailable system model is not an
 * exception the reader has to see.
 *
 * This class deliberately has two faces:
 * - [summarize] is the notes first rung. It returns one FACT Summary for a supplied chunk and attaches that
 *   chunk's utterance ids as coarse citations. It never invents action items, owners or due dates.
 * - [TextGenerator.generate] is for grammar-free text tasks. A request with a grammar is rejected rather
 *   than silently accepted with the constraint dropped; that is why NotesGenerator must call [summarize],
 *   not pass its six-column NotesGrammar here.
 *
 * The summarisation API has no system turn. A non-empty system prompt is prepended as instructions because
 * the notes template is the reason the call exists; that is the one shape this API can honestly carry.
 */
class MlKitTextGenerator private constructor(
    private val summarizer: Summarizer,
    private val capability: TextGeneratorAvailability.Available,
) : TextGenerator,
    SystemSummarizer {
    override val providerId: String get() = PROVIDER_ID

    override val summaryRung: String = SystemSummary.MLKIT_SUMMARY_RUNG

    override val capabilities: TextCapabilities =
        TextCapabilities(
            grammar = GrammarSupport.NONE,
            systemPrompt = false,
            streaming = false,
            typedSummary = true,
        )

    /**
     * The real first rung: one factual Summary for [chunk], citing every utterance id the caller supplied.
     * The citations are deliberately coarse — the whole chunk, not a per-sentence alignment the API cannot
     * provide.
     */
    override suspend fun summarize(
        chunk: SummaryChunk,
        deadlineMs: Long,
    ): SystemSummary {
        require(deadlineMs in 1..600_000) { "deadlineMs must be 1..600000, was $deadlineMs" }
        val startedNs = System.nanoTime()
        try {
            val summary =
                withTimeout(deadlineMs) {
                    summarizer.runInference(SummarizationRequest.builder(chunk.text).build()).awaitResult()
                }.summary.trim()
            if (summary.isEmpty()) {
                throw TextGenerationException(TextFailure.ENGINE_ERROR, "mlkit_empty_summary")
            }
            return SystemSummary(
                text = summary,
                citedUtteranceIds = chunk.utteranceIds,
                providerId = PROVIDER_ID,
                rung = SystemSummary.MLKIT_SUMMARY_RUNG,
                durationMs = (System.nanoTime() - startedNs) / 1_000_000,
            )
        } catch (error: TimeoutCancellationException) {
            throw TextGenerationException(TextFailure.DEADLINE, "mlkit_summary_deadline", error)
        } catch (error: TextGenerationException) {
            throw error
        } catch (error: GenAiException) {
            throw TextGenerationException(TextFailure.ENGINE_ERROR, error.message ?: "mlkit_error", error)
        } catch (error: IllegalStateException) {
            throw TextGenerationException(TextFailure.ENGINE_ERROR, error.message ?: "mlkit_closed", error)
        } catch (error: IllegalArgumentException) {
            throw TextGenerationException(TextFailure.ENGINE_ERROR, error.message ?: "mlkit_bad_request", error)
        }
    }

    /** What the capability check said at open time; repeated here for a caller that kept the instance. */
    suspend fun availability(): TextGeneratorAvailability = capability

    override suspend fun generate(request: GenerationRequest): GeneratedText {
        if (request.grammar.isNotBlank()) {
            throw TextGenerationException(
                TextFailure.GRAMMAR_REJECTED,
                "ML Kit summarisation has no grammar-constrained decode",
            )
        }
        require(request.prompt.isNotBlank()) { "prompt must not be blank" }
        require(request.maxTokens > 0) { "maxTokens must be positive" }
        val content =
            if (request.system.isBlank()) {
                request.prompt
            } else {
                // The summariser has no system role. The template is carried as instructions in the input,
                // which is the only contract this API actually honours.
                request.system + "\n\n" + request.prompt
            }
        val startedNs = System.nanoTime()
        try {
            val summary =
                withTimeout(request.deadlineMs) {
                    summarizer.runInference(SummarizationRequest.builder(content).build()).awaitResult()
                }.summary.trim()
            return GeneratedText(
                text = summary,
                providerId = PROVIDER_ID,
                // The API returns text, not a token count. Zero says "not reported" rather than inventing one.
                tokenCount = 0,
                durationMs = (System.nanoTime() - startedNs) / 1_000_000,
                complete = summary.isNotEmpty(),
            )
        } catch (error: TimeoutCancellationException) {
            throw TextGenerationException(TextFailure.DEADLINE, "mlkit_deadline", error)
        } catch (error: TextGenerationException) {
            throw error
        } catch (error: GenAiException) {
            throw TextGenerationException(TextFailure.ENGINE_ERROR, error.message ?: "mlkit_error", error)
        } catch (error: IllegalStateException) {
            throw TextGenerationException(TextFailure.ENGINE_ERROR, error.message ?: "mlkit_closed", error)
        } catch (error: IllegalArgumentException) {
            throw TextGenerationException(TextFailure.ENGINE_ERROR, error.message ?: "mlkit_bad_request", error)
        }
    }

    override fun close() = summarizer.close()

    companion object {
        const val PROVIDER_ID = "mlkit-genai-summarization"

        /** Check only, then close. Never downloads the feature. */
        suspend fun probe(context: Context): TextGeneratorAvailability {
            val summarizer =
                try {
                    create(context)
                } catch (error: IllegalStateException) {
                    return TextGeneratorAvailability.Unavailable(-1, error.message ?: "mlkit_client_unavailable")
                }
            return try {
                readAvailability(summarizer)
            } catch (error: GenAiException) {
                TextGeneratorAvailability.Unavailable(-1, error.message ?: "mlkit_probe_failed")
            } catch (error: IllegalStateException) {
                TextGeneratorAvailability.Unavailable(-1, error.message ?: "mlkit_probe_failed")
            } finally {
                summarizer.close()
            }
        }

        /**
         * The typed notes rung, without exposing the TextGenerator face. Null is the honest result for a
         * device without AICore, or one where the model is merely downloadable.
         */
        suspend fun openSummarizer(context: Context): SystemSummarizer? = open(context)

        /**
         * Returns a generator only when the feature is already AVAILABLE. Null is the honest result for a
         * device without AICore, or one where the model is merely downloadable.
         */
        @Suppress("SwallowedException") // A missing system model is a value here; probe() carries the reason.
        suspend fun open(context: Context): MlKitTextGenerator? {
            val summarizer =
                try {
                    create(context)
                } catch (error: IllegalStateException) {
                    return null
                }
            val availability =
                try {
                    readAvailability(summarizer)
                } catch (error: GenAiException) {
                    summarizer.close()
                    return null
                } catch (error: IllegalStateException) {
                    summarizer.close()
                    return null
                }
            if (availability !is TextGeneratorAvailability.Available) {
                summarizer.close()
                return null
            }
            return MlKitTextGenerator(summarizer, availability)
        }

        private fun create(context: Context): Summarizer =
            Summarization.getClient(
                SummarizerOptions
                    .builder(context)
                    .setInputType(SummarizerOptions.InputType.CONVERSATION)
                    .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
                    .setLanguage(SummarizerOptions.Language.ENGLISH)
                    // A note must not silently lose the end of a transcript; the caller chunks it instead.
                    .setLongInputAutoTruncationEnabled(false)
                    .build(),
            )

        private suspend fun readAvailability(summarizer: Summarizer): TextGeneratorAvailability {
            val status = summarizer.checkFeatureStatus().awaitResult()
            if (status != FeatureStatus.AVAILABLE) {
                return TextGeneratorAvailability.Unavailable(status, reasonFor(status))
            }
            val baseModel = runCatching { summarizer.getBaseModelName().awaitResult() }.getOrNull()
            return TextGeneratorAvailability.Available(PROVIDER_ID, baseModel)
        }

        private fun reasonFor(status: Int): String =
            when (status) {
                FeatureStatus.DOWNLOADABLE -> "system model is downloadable; Kiku does not download it"
                FeatureStatus.DOWNLOADING -> "system model is downloading"
                FeatureStatus.UNAVAILABLE -> "no AICore system model on this device"
                else -> "system model status $status"
            }
    }
}
