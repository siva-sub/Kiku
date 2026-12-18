package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.SlotName
import java.io.File

/** A runtime needs several immutable files; each file is independently pinned and verified. */
data class ModelArtifact(
    val name: String,
    val deliverable: Deliverable,
    /** Installed with the pack, but loaded only for playback, never alongside the pack runtime. */
    val playbackOnly: Boolean = false
)

enum class ModelRuntime {
    SHERPA_STREAMING_TRANSDUCER, SHERPA_OFFLINE_TRANSDUCER, SHERPA_STREAMING_CTC,
    SHERPA_ROUTED_TRANSDUCER, SHERPA_SPEAKER_EMBEDDING,
    SILERO_VAD, LITERT_WESPEAKER, PYANNOTE_SEGMENTATION, LLAMA_GGUF, LITERT_EMBEDDING,
    ONNX_SPEAKER_EMBEDDING, ONNX_STREAMING_CTC, LITERT_LM_TEXT, LITERT_LM_ASR, MOONSHINE_STREAMING
}

/** Catalogue grouping only: the existing DeliverableStore remains the sole model-byte writer. */
data class ModelPack(
    val id: String,
    val displayName: String,
    val slot: SlotName,
    val runtime: ModelRuntime,
    val artifacts: List<ModelArtifact>,
    val experimental: Boolean = false,
    val description: String = ""
) {
    val downloadBytes: Long get() = artifacts.sumOf { it.deliverable.downloadBytes }
    val residentBytes: Long get() = artifacts.sumOf { if (it.playbackOnly) 0L else it.deliverable.residentBytes }
}

/** Holds all constituent leases until the consuming native runtime has closed. */
class ModelPackLease(
    val pack: ModelPack,
    val files: Map<String, File>,
    private val release: () -> Unit
) : AutoCloseable {
    override fun close() = release()
}
