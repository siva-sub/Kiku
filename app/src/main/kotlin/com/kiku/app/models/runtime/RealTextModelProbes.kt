// llama.cpp open/generate boundaries throw platform exceptions; each maps to a named, content-free failure.
@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.kiku.app.models.runtime

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.ml.embedding.EmbeddingException
import com.kiku.ml.embedding.EmbeddingFailure
import com.kiku.ml.embedding.LlamaTextEmbedder
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.notes.NoteTemplates
import com.kiku.pipeline.notes.NotesFailure
import com.kiku.pipeline.notes.NotesFailurePhase
import com.kiku.pipeline.notes.NotesGenerator
import com.kiku.pipeline.notes.NotesOutcome
import java.io.File
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.text.TextFailureReport
import com.kiku.pipeline.text.TextFailureStage
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException

/**
 * The two llama.cpp families. Qwen runs the real notes grammar over a tiny synthetic typed transcript; the
 * embedder returns a real vector that the checker validates for finite values, unit norm and catalogue dimension.
 */
internal suspend fun openNotesProbe(lease: ModelPackLease): ModelRuntimeProbe =
    try {
        NotesRuntimeProbe(LlamaTextGenerator.open(lease))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw textOpenFailure(error)
    }

@Suppress("TooGenericExceptionCaught", "SwallowedException", "ThrowsCount") // one named failure per phase
internal fun openLiteRtLmNotesProbe(lease: ModelPackLease): ModelRuntimeProbe {
    val directory = lease.files.values.firstOrNull()?.parentFile
        ?: throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LEASE, "NOTES_FILE_MISSING")
    val model = directory.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".litertlm") }
        ?: throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LEASE, "NOTES_FILE_MISSING")
    val type = try {
        Class.forName("com.kiku.ml.litertlm.LiteRtLmTextGenerator")
    } catch (error: ClassNotFoundException) {
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.CONFIG, "LITERTLM_NOT_IN_BUILD")
    }
    val generator = try {
        type.getConstructor(File::class.java, String::class.java, Int::class.java, Int::class.java,
            Boolean::class.java, File::class.java, String::class.java)
            .newInstance(model, "lfm3-litertlm", 2048, 4, false, null, lease.pack.displayName) as TextGenerator
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, "NOTES_OPEN_FAILED",
            error::class.simpleName)
    }
    return NotesRuntimeProbe(generator)
}

internal suspend fun openEmbeddingProbe(lease: ModelPackLease): ModelRuntimeProbe =
    try {
        EmbeddingRuntimeProbe(LlamaTextEmbedder.open(lease))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: EmbeddingException) {
        throw ModelRuntimeProbeException(ModelRuntimeCheckPhase.LOAD, error.failure.name)
    } catch (error: Exception) {
        throw ModelRuntimeProbeException(
            ModelRuntimeCheckPhase.LOAD, "EMBEDDING_OPEN_FAILED", error::class.simpleName
        )
    }

private fun textOpenFailure(error: Exception): ModelRuntimeProbeException {
    val report = error as? TextFailureReport
    return ModelRuntimeProbeException(
        phase = report?.stage?.toCheckPhase() ?: ModelRuntimeCheckPhase.LOAD,
        code = report?.code ?: "TEXT_RUNTIME_OPEN_FAILED",
        safeCause = report?.safeCause
    )
}

private fun TextFailureStage.toCheckPhase(): ModelRuntimeCheckPhase = when (this) {
    TextFailureStage.LOAD -> ModelRuntimeCheckPhase.LOAD
    TextFailureStage.GRAMMAR -> ModelRuntimeCheckPhase.GRAMMAR
    TextFailureStage.CONTEXT -> ModelRuntimeCheckPhase.CONTEXT
    TextFailureStage.GENERATION -> ModelRuntimeCheckPhase.INFERENCE
}

private fun NotesFailurePhase.toCheckPhase(): ModelRuntimeCheckPhase = when (this) {
    NotesFailurePhase.LOAD -> ModelRuntimeCheckPhase.LOAD
    NotesFailurePhase.GRAMMAR -> ModelRuntimeCheckPhase.GRAMMAR
    NotesFailurePhase.CONTEXT -> ModelRuntimeCheckPhase.CONTEXT
    NotesFailurePhase.GENERATION,
    NotesFailurePhase.PARSE,
    NotesFailurePhase.EMPTY_OUTPUT -> ModelRuntimeCheckPhase.INFERENCE
}

private class NotesRuntimeProbe(private val generator: TextGenerator) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult {
        val result = NotesGenerator(
            rungs = listOf(NotesRung(generator.providerId, generator)),
            deadlineMsPerChunk = 120_000
        ).generate(
            transcript = SYNTHETIC_TRANSCRIPT,
            template = NoteTemplates.generic,
            participants = listOf("Ana")
        )
        if (result.outcome !is NotesOutcome.Generated) {
            throw notesProbeFailure(result.stats.attempts.firstOrNull()?.failure)
        }
        val bullets = result.version?.bullets.orEmpty()
        return ModelRuntimeProbeResult.NotesGenerated(
            bullets = bullets.size,
            citations = bullets.sumOf { it.citations.size }
        )
    }

    override fun close() = generator.close()
}

/** A notes outcome that is not `Generated` is an inference failure, never a loaded-only claim. */
internal fun notesProbeFailure(failure: NotesFailure?): ModelRuntimeProbeException =
    ModelRuntimeProbeException(
        phase = failure?.phase?.toCheckPhase() ?: ModelRuntimeCheckPhase.INFERENCE,
        code = failure?.code ?: "QWEN_NOTES_NOT_GENERATED",
        safeCause = failure?.safeCause
    )

private class EmbeddingRuntimeProbe(private val embedder: LlamaTextEmbedder) : ModelRuntimeProbe {
    override suspend fun run(): ModelRuntimeProbeResult =
        try {
            ModelRuntimeProbeResult.EmbeddingValidated(embedder.embed("Kiku runtime check"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: EmbeddingException) {
            throw ModelRuntimeProbeException(error.failure.toCheckPhase(), error.failure.name)
        }

    override fun close() = embedder.close()
}

private fun EmbeddingFailure.toCheckPhase(): ModelRuntimeCheckPhase = when (this) {
    EmbeddingFailure.NATIVE_MISSING,
    EmbeddingFailure.MODEL_FILE_MISSING,
    EmbeddingFailure.MODEL_SIZE_MISMATCH,
    EmbeddingFailure.MODEL_SLOT_MISMATCH,
    EmbeddingFailure.MODEL_LOAD_FAILED -> ModelRuntimeCheckPhase.LOAD

    EmbeddingFailure.INPUT_TOO_LONG,
    EmbeddingFailure.EMPTY_VECTOR,
    EmbeddingFailure.ENGINE_ERROR,
    EmbeddingFailure.ALREADY_CLOSED -> ModelRuntimeCheckPhase.INFERENCE
}

/** Clearly synthetic: no user meeting, no store, no user text. */
private val SYNTHETIC_TRANSCRIPT = listOf(
    Utterance(
        id = "runtime-check-u1",
        sessionId = "runtime-check",
        stream = Stream.ME,
        speaker = SpeakerLabel.You,
        text = "We need the 40-seat tier and SSO by Friday.",
        cleanupStatus = CleanupStatus.COMPLETED,
        startMs = 0,
        endMs = 3_000
    ),
    Utterance(
        id = "runtime-check-u2",
        sessionId = "runtime-check",
        stream = Stream.THEM,
        speaker = SpeakerLabel.Them,
        text = "Ana will confirm pricing with finance tomorrow.",
        cleanupStatus = CleanupStatus.COMPLETED,
        startMs = 3_000,
        endMs = 6_000
    )
)
