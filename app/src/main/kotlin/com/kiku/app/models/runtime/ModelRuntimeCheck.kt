package com.kiku.app.models.runtime

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime

/**
 * The health a model row can show. [DOWNLOADED] is the repository-row state before any runtime check; the
 * checker itself returns one of the other four and never claims a load or inference it did not perform.
 */
enum class ModelRuntimeHealth {
    DOWNLOADED,
    FILES_VERIFIED,
    LOADED_ONLY,
    INFERENCE_CHECKED,
    FAILED
}

/** Whether this build has a production checker for the pack's runtime family. */
enum class ModelRuntimeSupport { SUPPORTED, UNSUPPORTED }

/** The runtime families this backend knows how to exercise with their production constructors. */
enum class ModelRuntimeFamily {
    STREAMING_CTC_ASR,
    STREAMING_TRANSDUCER_ASR,
    OFFLINE_TRANSDUCER_ASR,
    SILERO_VAD,
    LITERT_DIARIZATION,
    LITERT_SPEAKER_EMBEDDING,
    ONNX_SPEAKER_EMBEDDING,
    ONNX_STREAMING_CTC_ASR,
    MOONSHINE_STREAMING_ASR,
    LITERT_LM_ASR,
    LLAMA_NOTES,
    LITERT_LM_NOTES,
    LLAMA_EMBEDDING,
    UNSUPPORTED
}

/** Where a check stopped. [safeCause] on a failure may only contain a code or an identifier. */
enum class ModelRuntimeCheckPhase { CONFIG, LEASE, LOAD, GRAMMAR, CONTEXT, INFERENCE }

/** The kind of evidence a check collected. No evidence carries transcript text or model output. */
enum class ModelRuntimeEvidenceKind {
    FILES_VERIFIED,
    RUNTIME_LOADED,
    NOTES_GENERATED,
    EMBEDDING_VALIDATED,
    SPEECH_TRANSCRIBED,
    VAD_SPEECH_DETECTED,
    DIARIZATION_SPANS,
    SPEAKER_VECTOR
}

/** One immutable fact about a checked deliverable, safe to persist and show. */
data class ModelRuntimeArtifactIdentity(
    val name: String,
    val deliverableId: String,
    val sha256: String,
    val downloadBytes: Long
)

/**
 * The pack and build identity a result belongs to.
 *
 * [runtimeVersionToken] is supplied by the caller and must identify the app/native build (for example the
 * version name plus build fingerprint), never `versionCode` alone. [installationToken] is the caller's
 * per-install key (for example `PackageInfo.lastUpdateTime` plus the APK digest) and is unused unless health
 * is persisted; this checker itself persists nothing.
 */
data class ModelRuntimeIdentity(
    val packId: String,
    val displayName: String,
    val slot: SlotName,
    val runtime: ModelRuntime,
    val family: ModelRuntimeFamily,
    val artifacts: List<ModelRuntimeArtifactIdentity>,
    val runtimeVersionToken: String,
    val installationToken: String?
) {
    companion object {
        fun of(
            lease: ModelPackLease,
            family: ModelRuntimeFamily,
            runtimeVersionToken: String,
            installationToken: String?
        ): ModelRuntimeIdentity = ModelRuntimeIdentity(
            packId = lease.pack.id,
            displayName = lease.pack.displayName,
            slot = lease.pack.slot,
            runtime = lease.pack.runtime,
            family = family,
            artifacts = lease.pack.artifacts.map { artifact ->
                ModelRuntimeArtifactIdentity(
                    name = artifact.name,
                    deliverableId = artifact.deliverable.id,
                    sha256 = artifact.deliverable.sha256,
                    downloadBytes = artifact.deliverable.downloadBytes
                )
            },
            runtimeVersionToken = runtimeVersionToken,
            installationToken = installationToken?.takeIf { it.isNotBlank() }
        )
    }
}

/** A content-free checkpoint. [code] is stable; [detail] is counts/identifiers only. */
data class ModelRuntimeEvidence(
    val kind: ModelRuntimeEvidenceKind,
    val code: String,
    val detail: String? = null
)

/** A content-free failure; no prompt, transcript, model output or credential is allowed here. */
data class ModelRuntimeFailure(
    val phase: ModelRuntimeCheckPhase,
    val code: String,
    val safeCause: String? = null
)

/** A named reason this build has no production checker for a runtime family. */
data class ModelRuntimeUnsupported(val code: String, val message: String)

/**
 * The typed answer for one pack. [health] is what the UI shows, [support] says whether the build could check
 * the family at all, and [failure]/[unsupported] are set only for their matching health.
 */
data class ModelRuntimeCheckResult(
    val identity: ModelRuntimeIdentity,
    val health: ModelRuntimeHealth,
    val support: ModelRuntimeSupport,
    val evidence: List<ModelRuntimeEvidence>,
    val failure: ModelRuntimeFailure? = null,
    val unsupported: ModelRuntimeUnsupported? = null
) {
    init {
        require((health == ModelRuntimeHealth.FAILED) == (failure != null)) {
            "FAILED requires exactly one failure"
        }
        require(unsupported == null || health == ModelRuntimeHealth.FILES_VERIFIED) {
            "unsupported accompanies only the files-verified health"
        }
    }
}
