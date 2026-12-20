package com.kiku.app.controller

import com.kiku.ml.embedding.LlamaTextEmbedder
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.ml.text.SummaryChunk
import com.kiku.ml.text.SystemSummarizer
import com.kiku.ml.text.TextFailure
import com.kiku.ml.text.TextGenerationException
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/**
 * The adapters that make an existing runtime fit a Kiku port without pretending it has a capability it lacks.
 *
 * ML Kit's summariser has no system role and no grammar: the typed contract is carried in the prompt and
 * `NotesParser` rejects a non-conforming answer whole. The gateway embedder is a thin audited view of
 * `ProviderGateway.embed`; it never opens a socket itself (ADR-0022).
 */
internal class SystemTypedNotes(private val summarizer: SystemSummarizer) : TextGenerator {
    override val providerId: String get() = summarizer.summaryRung

    /**
     * The typed ML Kit rung (ADR-0010). The summariser has no grammar and no action-item schema, so it
     * returns one FACT Summary for the chunk; that summary becomes the six-field line `NotesParser` already
     * validates, citing every utterance id the chunk carried. No owner, due date or action item is invented.
     */
    override suspend fun generate(request: GenerationRequest): GeneratedText {
        val chunk = chunkFor(request)
            ?: throw TextGenerationException(TextFailure.ENGINE_ERROR, "system summary prompt has no chunk")
        val summary = summarizer.summarize(chunk, request.deadlineMs)
        val text = summary.text.replace(Regex("\\s+"), " ").trim()
        val citations = summary.citedUtteranceIds.joinToString(",")
        val line = "${summary.section}\t${summary.bulletKind}\t$text\t$citations\t\t"
        return GeneratedText(
            text = line,
            providerId = summary.providerId,
            tokenCount = 0,
            durationMs = summary.durationMs,
            complete = text.isNotEmpty()
        )
    }

    override fun close() = summarizer.close()

    /** Recover the transcript chunk and its ids from the deterministic notes prompt. */
    private fun chunkFor(request: GenerationRequest): SummaryChunk? {
        val ids = CITE_LINE.find(request.system)?.groupValues?.getOrNull(1)
            ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: return null
        if (ids.isEmpty()) return null
        val lines = request.prompt.lineSequence()
            .dropWhile { it.trim() != "TRANSCRIPT:" }
            .drop(1)
            .takeWhile { it.isNotBlank() && !it.startsWith("MY NOTES") }
            .mapNotNull { line -> TRANSCRIPT_LINE.matchEntire(line.trim()) }
            .filter { match -> match.groupValues[1].trim() in ids }
            .map { match -> "[${match.groupValues[1].trim()}] ${match.groupValues[2].trim()}" }
            .toList()
        if (lines.isEmpty()) return null
        return SummaryChunk(lines.joinToString("\n"), ids)
    }

    private companion object {
        val CITE_LINE = Regex("""Cite only these utterance ids:\s*([^\n]+)""")
        val TRANSCRIPT_LINE = Regex("""^\[([^]]+)]\s+[^:]+:\s*(.*)$""")
    }
}


/**
 * OpenAI-compatible endpoints need only ordinary chat messages. The external notes rung asks for cited JSON
 * and validates it locally; never send a GBNF grammar a provider may reject or silently ignore.
 */
internal class PromptTypedNotes(private val inner: TextGenerator) : TextGenerator {
    override val providerId: String get() = inner.providerId
    override val supportsGrammar: Boolean get() = false

    override suspend fun generate(request: GenerationRequest): GeneratedText =
        inner.generate(request.copy(grammar = ""))

    override fun close() = inner.close()
}

internal class LlamaEmbedderAdapter(
    private val inner: LlamaTextEmbedder,
    pack: ModelPack
) : TextEmbedder {
    override val modelId: String = pack.artifacts.single().deliverable.id

    override suspend fun embed(texts: List<String>): List<FloatArray?> = texts.map { text ->
        runCatching { boundedEmbedding(text, inner::embed) }.getOrElse { error ->
            if (error is CancellationException) throw error
            null
        }
    }

    override fun close() = inner.close()
}

internal interface SessionAwareTextEmbedder {
    fun useSession(sessionId: String)
}

/**
 * A text generator whose close waits for an in-flight native call instead of destroying the model under it.
 *
 * TextRuntimes retires a cached generator when the session, model, provider or endpoint changes. A retired
 * generator refuses new calls, lets the running one finish, then closes its lease and releases the reservation.
 */
internal class ManagedTextGenerator(
    private val inner: TextGenerator,
    private val onClosed: () -> Unit
) : TextGenerator {
    private val lock = Any()
    private val drained = CompletableDeferred<Unit>()
    private var active = 0
    private var retired = false
    private var closed = false

    override val providerId: String get() = inner.providerId

    override suspend fun generate(request: GenerationRequest): GeneratedText = generate(request, null)

    /** Streaming must hold the same lease through the last native callback as an ordinary decode. */
    suspend fun generate(request: GenerationRequest, onPartial: ((String) -> Unit)?): GeneratedText {
        synchronized(lock) {
            check(!retired) { "The text model was released for another action; try again" }
            active++
        }
        try {
            return if (inner is LlamaTextGenerator) inner.generate(request, onPartial) else inner.generate(request)
        } finally {
            finishCall()
        }
    }

    /** Stop new calls and close once the running one returns. */
    fun retire() {
        val closeNow = synchronized(lock) {
            retired = true
            active == 0 && !closed
        }
        if (closeNow) closeInner()
    }

    override fun close() = retire()

    fun hasActiveCall(): Boolean = synchronized(lock) { active > 0 }

    fun isClosed(): Boolean = synchronized(lock) { closed }

    suspend fun awaitClosed() = drained.await()

    private fun finishCall() {
        val closeNow = synchronized(lock) {
            active--
            active == 0 && retired && !closed
        }
        if (closeNow) closeInner()
    }

    private fun closeInner() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        runCatching { inner.close() }
        onClosed()
        drained.complete(Unit)
    }
}

/** A local embedder that releases its ADR-0005 reservation when the index closes it. */
internal class ReservedTextEmbedder(
    private val inner: TextEmbedder,
    private val release: () -> Unit
) : TextEmbedder {
    override val modelId: String get() = inner.modelId
    private var closed = false

    override suspend fun embed(texts: List<String>): List<FloatArray?> = inner.embed(texts)

    override fun close() {
        if (closed) return
        closed = true
        runCatching { inner.close() }
        release()
    }
}

internal class GatewayTextEmbedder(
    private var sessionId: String,
    private val providers: ProviderActions,
    private val call: suspend (String, List<String>) -> List<List<Float>>,
    providerId: String
) : TextEmbedder, SessionAwareTextEmbedder {
    override val modelId: String = "gateway:$providerId"

    @Synchronized
    override fun useSession(sessionId: String) {
        this.sessionId = sessionId
    }

    override suspend fun embed(texts: List<String>): List<FloatArray?> {
        val session = synchronized(this) { sessionId }
        return try {
            call(session, texts).map { vector -> vector.toFloatArray().takeIf { it.isNotEmpty() } }
        } finally {
            providers.persistAudit(session)
        }
    }

    override fun close() = Unit
}
