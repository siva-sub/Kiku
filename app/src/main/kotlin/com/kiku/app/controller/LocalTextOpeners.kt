// Native model boundaries throw runtime exceptions that become a named rung reason.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.core.SlotName
import com.kiku.ml.embedding.LlamaTextEmbedder
import com.kiku.ml.text.GrammarSupport
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.pipeline.retrieval.TextEmbedder
import kotlinx.coroutines.CancellationException

/** Opens the two on-device llama.cpp runtimes and takes their ADR-0005 reservations in one place. */
internal class LocalTextOpeners(private val env: AppEnvironment) {

    suspend fun openLocalQuery(requireGrammar: Boolean = false): OpenedTextRuntime {
        val pack = env.selectedPack(SlotName.NOTES)
            ?: error("No on-device suggestions model is catalogued")
        val reservation = when (val admission = RuntimeBudget.admit(env, ModelOwner.QUERY, listOf(pack))) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> error(admission.reason)
        }
        val lease = env.models.lease(pack.id)
        if (lease == null) {
            reservation.close()
            error("${pack.displayName} is not installed")
        }
        val generator = try {
            LlamaTextGenerator.open(lease)
        } catch (cancelled: CancellationException) {
            lease.close()
            reservation.close()
            throw cancelled
        } catch (error: Exception) {
            lease.close()
            reservation.close()
            throw error
        }
        if (!generator.capabilities.systemPrompt) {
            generator.close()
            reservation.close()
            error("the local runtime cannot carry a system prompt")
        }
        if (requireGrammar && generator.capabilities.grammar != GrammarSupport.GBNF) {
            generator.close()
            reservation.close()
            error("the local runtime does not enforce the chat grammar")
        }
        return OpenedTextRuntime(generator) { reservation.close() }
    }

    /** Manual library chat needs a real GBNF-constrained Qwen; a runtime without grammar must refuse, not guess. */
    suspend fun openLocalChat(): OpenedTextRuntime = openLocalQuery(requireGrammar = true)

    suspend fun openLocalEmbedder(live: Boolean): TextRuntimes.EmbeddingPlan {
        val pack = env.selectedPack(SlotName.EMBEDDING)
            ?: return TextRuntimes.EmbeddingPlan(
                null, "no embedding model is catalogued; retrieval is BM25-only"
            )
        val reservation = when (val admission = RuntimeBudget.admit(
            env, ModelOwner.EMBEDDING, listOf(pack), includeLive = live || RuntimeBudget.anyCaptureActive(env)
        )) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> return TextRuntimes.EmbeddingPlan(null, admission.reason)
        }
        val lease = env.models.lease(pack.id)
            ?: return TextRuntimes.EmbeddingPlan(
                null, "${pack.displayName} is not installed; retrieval is BM25-only"
            ).also { reservation.close() }
        return try {
            val inner = LlamaTextEmbedder.open(lease)
            TextRuntimes.EmbeddingPlan(
                ReservedTextEmbedder(LlamaEmbedderAdapter(inner, pack)) { reservation.close() }, null
            )
        } catch (cancelled: CancellationException) {
            runCatching { lease.close() }
            reservation.close()
            throw cancelled
        } catch (error: Exception) {
            runCatching { lease.close() }
            reservation.close()
            TextRuntimes.EmbeddingPlan(
                null, "embedding model unavailable: ${error.message ?: error::class.simpleName}"
            )
        }
    }
}
