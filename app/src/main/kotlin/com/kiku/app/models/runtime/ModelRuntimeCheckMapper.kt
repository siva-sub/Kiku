package com.kiku.app.models.runtime

import com.kiku.pipeline.model.ModelPackLease
import kotlin.math.abs
import kotlin.math.sqrt
import java.util.Locale

/** Maps measured probe results to the typed health result. Kept separate so the checker stays a short flow. */
internal object ModelRuntimeCheckMapper {

    /** Evidence for a lease whose every artifact was re-hashed; never emit this from an existence check. */
    fun filesEvidence(lease: ModelPackLease): ModelRuntimeEvidence = ModelRuntimeEvidence(
        kind = ModelRuntimeEvidenceKind.FILES_VERIFIED,
        code = "LEASE_ARTIFACTS_MATCH",
        detail = "artifacts=${lease.pack.artifacts.size}"
    )

    fun map(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult,
        expectedEmbeddingDimensions: Int
    ): ModelRuntimeCheckResult = when (result) {
        ModelRuntimeProbeResult.LoadedOnly -> loadedOnly(identity, plan, fileEvidence)
        is ModelRuntimeProbeResult.NotesGenerated -> notes(identity, plan, fileEvidence, result)
        is ModelRuntimeProbeResult.EmbeddingValidated ->
            embedding(identity, plan, fileEvidence, result, expectedEmbeddingDimensions)
        is ModelRuntimeProbeResult.SpeechTranscribed -> speech(identity, plan, fileEvidence, result)
        is ModelRuntimeProbeResult.VadDetected -> vad(identity, plan, fileEvidence, result)
        is ModelRuntimeProbeResult.DiarizationLabelled -> diarization(identity, plan, fileEvidence, result)
        is ModelRuntimeProbeResult.SpeakerEmbedded -> speaker(identity, plan, fileEvidence, result)
    }

    fun failed(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        phase: ModelRuntimeCheckPhase,
        code: String,
        safeCause: String? = null,
        evidence: List<ModelRuntimeEvidence> = emptyList()
    ): ModelRuntimeCheckResult = ModelRuntimeCheckResult(
        identity = identity,
        health = ModelRuntimeHealth.FAILED,
        support = supportOf(plan),
        evidence = evidence,
        failure = failureOf(phase, code, safeCause)
    )

    fun unsupported(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence
    ): ModelRuntimeCheckResult = ModelRuntimeCheckResult(
        identity = identity,
        health = ModelRuntimeHealth.FILES_VERIFIED,
        support = ModelRuntimeSupport.UNSUPPORTED,
        evidence = listOf(
            fileEvidence,
            ModelRuntimeEvidence(
                ModelRuntimeEvidenceKind.FILES_VERIFIED,
                "RUNTIME_FAMILY_UNSUPPORTED",
                plan.family.name
            )
        ),
        unsupported = ModelRuntimeUnsupported(
            "RUNTIME_FAMILY_UNSUPPORTED",
            "No production checker exists for ${plan.family.name}"
        )
    )

    fun loadedOnly(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence
    ): ModelRuntimeCheckResult = checked(
        identity, plan, ModelRuntimeHealth.LOADED_ONLY,
        listOf(
            fileEvidence,
            ModelRuntimeEvidence(ModelRuntimeEvidenceKind.RUNTIME_LOADED, "LOADED_NO_INFERENCE")
        )
    )

    fun notes(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult.NotesGenerated
    ): ModelRuntimeCheckResult =
        if (result.bullets <= 0 || result.citations < result.bullets) {
            failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "NOTES_EMPTY_OR_UNCITED",
                "bullets=${result.bullets},citations=${result.citations}", listOf(fileEvidence)
            )
        } else {
            checked(
                identity, plan, ModelRuntimeHealth.INFERENCE_CHECKED,
                listOf(
                    fileEvidence,
                    ModelRuntimeEvidence(
                        ModelRuntimeEvidenceKind.NOTES_GENERATED,
                        "QWEN_NOTES_GENERATED",
                        "bullets=${result.bullets},citations=${result.citations}"
                    )
                )
            )
        }

    fun embedding(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult.EmbeddingValidated,
        expectedDimensions: Int
    ): ModelRuntimeCheckResult = vector(
        identity, plan, fileEvidence, result.vector, expectedDimensions, "EMBEDDING"
    )

    fun speaker(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult.SpeakerEmbedded
    ): ModelRuntimeCheckResult = vector(
        identity, plan, fileEvidence, result.vector, expectedDimensions = null, prefix = "SPEAKER"
    )

    fun speech(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult.SpeechTranscribed
    ): ModelRuntimeCheckResult =
        if (result.characters <= 0) {
            failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "ASR_EMPTY_TRANSCRIPT",
                "characters=0", listOf(fileEvidence)
            )
        } else {
            checked(
                identity, plan, ModelRuntimeHealth.INFERENCE_CHECKED,
                listOf(
                    fileEvidence,
                    ModelRuntimeEvidence(
                        ModelRuntimeEvidenceKind.SPEECH_TRANSCRIBED,
                        "ASR_SPEECH_TRANSCRIBED",
                        "characters=${result.characters}"
                    )
                )
            )
        }

    fun vad(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult.VadDetected
    ): ModelRuntimeCheckResult {
        if (result.totalChunks <= 0) {
            return failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "VAD_FIXTURE_TOO_SHORT",
                "chunks=0", listOf(fileEvidence)
            )
        }
        if (result.speechChunks <= 0) {
            return failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "VAD_NO_SPEECH",
                "chunks=${result.totalChunks}", listOf(fileEvidence)
            )
        }
        return checked(
            identity, plan, ModelRuntimeHealth.INFERENCE_CHECKED,
            listOf(
                fileEvidence,
                ModelRuntimeEvidence(
                    ModelRuntimeEvidenceKind.VAD_SPEECH_DETECTED,
                    "VAD_SPEECH_DETECTED",
                    "speech_chunks=${result.speechChunks},total_chunks=${result.totalChunks}"
                )
            )
        )
    }

    fun diarization(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        result: ModelRuntimeProbeResult.DiarizationLabelled
    ): ModelRuntimeCheckResult =
        if (result.spans <= 0) {
            failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "DIARIZATION_NO_SPANS",
                "spans=0", listOf(fileEvidence)
            )
        } else {
            checked(
                identity, plan, ModelRuntimeHealth.INFERENCE_CHECKED,
                listOf(
                    fileEvidence,
                    ModelRuntimeEvidence(
                        ModelRuntimeEvidenceKind.DIARIZATION_SPANS,
                        "DIARIZATION_LABELLED",
                        "spans=${result.spans}"
                    )
                )
            )
        }

    private fun vector(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        fileEvidence: ModelRuntimeEvidence,
        vector: FloatArray,
        expectedDimensions: Int?,
        prefix: String
    ): ModelRuntimeCheckResult {
        if (vector.isEmpty()) {
            return failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "${prefix}_EMPTY_VECTOR",
                "dim=0", listOf(fileEvidence)
            )
        }
        if (vector.any { !it.isFinite() }) {
            return failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "${prefix}_NON_FINITE",
                "dim=${vector.size}", listOf(fileEvidence)
            )
        }
        if (expectedDimensions != null && vector.size != expectedDimensions) {
            return failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "${prefix}_DIMENSION_MISMATCH",
                "expected=$expectedDimensions,actual=${vector.size}", listOf(fileEvidence)
            )
        }
        val norm = sqrt(vector.fold(0.0) { sum, value -> sum + value.toDouble() * value.toDouble() })
        if (abs(norm - 1.0) > UNIT_TOLERANCE) {
            return failed(
                identity, plan, ModelRuntimeCheckPhase.INFERENCE, "${prefix}_NOT_UNIT",
                "norm=%.4f".format(Locale.ROOT, norm), listOf(fileEvidence)
            )
        }
        val kind = if (prefix == "EMBEDDING") {
            ModelRuntimeEvidenceKind.EMBEDDING_VALIDATED
        } else {
            ModelRuntimeEvidenceKind.SPEAKER_VECTOR
        }
        return checked(
            identity, plan, ModelRuntimeHealth.INFERENCE_CHECKED,
            listOf(
                fileEvidence,
                ModelRuntimeEvidence(
                    kind,
                    "${prefix}_VALIDATED",
                    "dim=${vector.size},norm=%.3f".format(Locale.ROOT, norm)
                )
            )
        )
    }

    private fun checked(
        identity: ModelRuntimeIdentity,
        plan: ModelRuntimePlan,
        health: ModelRuntimeHealth,
        evidence: List<ModelRuntimeEvidence>
    ): ModelRuntimeCheckResult = ModelRuntimeCheckResult(
        identity = identity,
        health = health,
        support = supportOf(plan),
        evidence = evidence
    )

    private fun failureOf(
        phase: ModelRuntimeCheckPhase,
        code: String,
        safeCause: String?
    ): ModelRuntimeFailure = ModelRuntimeFailure(phase, code, safeCause)

    private fun supportOf(plan: ModelRuntimePlan): ModelRuntimeSupport =
        if (plan.loadSupported) ModelRuntimeSupport.SUPPORTED else ModelRuntimeSupport.UNSUPPORTED

    private const val UNIT_TOLERANCE = 1e-3
}
