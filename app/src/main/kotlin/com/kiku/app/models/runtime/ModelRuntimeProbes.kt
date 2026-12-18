package com.kiku.app.models.runtime

import com.kiku.pipeline.model.ModelPackLease
import java.io.File

/**
 * What a real probe measured. Only values the runtime actually produced are carried here; the checker turns
 * them into health and evidence.
 */
internal sealed interface ModelRuntimeProbeResult {
    /** The runtime loaded, but no inference was run because no real speech fixture was supplied. */
    data object LoadedOnly : ModelRuntimeProbeResult

    data class NotesGenerated(val bullets: Int, val citations: Int) : ModelRuntimeProbeResult

    data class EmbeddingValidated(val vector: FloatArray) : ModelRuntimeProbeResult

    data class SpeechTranscribed(val characters: Int) : ModelRuntimeProbeResult

    data class VadDetected(val speechChunks: Int, val totalChunks: Int) : ModelRuntimeProbeResult

    data class DiarizationLabelled(val spans: Int) : ModelRuntimeProbeResult

    data class SpeakerEmbedded(val vector: FloatArray) : ModelRuntimeProbeResult
}

/** A content-free probe failure. The checker maps it directly into [ModelRuntimeFailure]. */
internal class ModelRuntimeProbeException(
    val phase: ModelRuntimeCheckPhase,
    val code: String,
    val safeCause: String? = null
) : Exception(code)

/** One opened runtime. The checker owns and closes it; it must never close the caller's model lease. */
internal interface ModelRuntimeProbe : AutoCloseable {
    suspend fun run(): ModelRuntimeProbeResult

    override fun close()
}

/**
 * Opens the production constructor for a supported family. The checker passes a borrowed lease whose close is
 * a no-op, so a runtime that closes its lease cannot release the caller's model bytes.
 */
internal interface ModelRuntimeProbes {
    suspend fun open(lease: ModelPackLease, speechFixture: File?): ModelRuntimeProbe
}
